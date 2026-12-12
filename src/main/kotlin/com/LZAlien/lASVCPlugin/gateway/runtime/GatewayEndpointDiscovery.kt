package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.*
import com.LZAlien.lASVCPlugin.gateway.login.*
import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.velocitypowered.api.proxy.ProxyServer
import java.io.StringReader
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicReference

/** Discovery never creates business bindings. Each admission resolves the current endpoint on the backend. */
class GatewayEndpointDiscovery(
    private val proxy: ProxyServer, private val base: URI, credential: GatewayServiceCredential,
    private val transport: GatewayHttpTransport, private val backend: TargetAdmission,
    private val waitingServer: String? = null,
    private val waitingAddress: java.net.InetSocketAddress? = null,
) : TargetAdmission, AutoCloseable {
    private data class Endpoint(val id: UUID, val name: String, val address: String, val port: Int, val present: Boolean, val revision: Long, val server: String?)
    private data class Inventory(val revision: Long, val endpoints: Map<String, Endpoint>)
    private val headers = mapOf("Authorization" to "Bearer ${credential.value}")
    private val current = AtomicReference<Inventory?>()
    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "laslog-endpoint-discovery").apply { isDaemon = true } }
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean()
    private val stopped = java.util.concurrent.atomic.AtomicBoolean()
    private val available = java.util.concurrent.atomic.AtomicBoolean()
    private val refreshLock = Any()
    private var flight: CompletableFuture<Inventory>? = null
    private fun gameplayServers() = proxy.allServers.filterNot { it.serverInfo.name.equals(waitingServer, ignoreCase = true) || it.serverInfo.address == waitingAddress }
    fun names(): Set<String> = gameplayServers().map { it.serverInfo.name }.toSet()
    fun start(core: LoginCoordinator, interval: Duration) {
        worker.scheduleWithFixedDelay({
            if (stopped.get() || !refreshing.compareAndSet(false, true)) return@scheduleWithFixedDelay
            try {
                core.discoverTargets(names())
                refresh().whenComplete { _, failure -> if (failure != null) available.set(false); refreshing.set(false) }
            } catch (_: Exception) { available.set(false); refreshing.set(false) }
        }, 0, interval.toMillis(), TimeUnit.MILLISECONDS)
    }
    private fun local() = gameplayServers().also { require(it.size <= 100) }.associate { registered ->
        val info = registered.serverInfo
        require(Regex("[A-Za-z0-9_-]{1,64}").matches(info.name))
        info.name to (info.address.hostString to info.address.port)
    }
    private fun read(): CompletableFuture<Inventory> = transport.get(base.resolve("endpoints"), headers).thenApply { response ->
        check(response.statusCode() == 200 && response.headers().firstValue("Content-Type").orElse("").substringBefore(';').trim() == "application/json")
        decode(response.body()).also(::publish)
    }
    private fun publish(value: Inventory) {
        current.updateAndGet { old ->
            check(old == null || old.revision != value.revision || old == value) { "Contradictory endpoint inventory" }
            if (old != null && old.revision > value.revision) old else value
        }
    }
    private fun refresh(): CompletableFuture<Inventory> = synchronized(refreshLock) {
        flight?.let { return@synchronized it }
        val result = CompletableFuture<Inventory>(); flight = result
        refreshInventory().whenComplete { value, failure ->
            synchronized(refreshLock) { if (flight === result) flight = null }
            if (failure != null) { available.set(false); result.completeExceptionally(failure) }
            else if (stopped.get()) result.completeExceptionally(IllegalStateException("Endpoint discovery stopped"))
            else { available.set(true); result.complete(value) }
        }
        result
    }
    private fun refreshInventory(): CompletableFuture<Inventory> = read().thenCompose { inventory ->
        val local = local()
        val present = inventory.endpoints.values.filter { it.present }.associate { it.name to (it.address to it.port) }
        if (present == local) CompletableFuture.completedFuture(inventory)
        else {
            val body = JsonObject().apply {
                addProperty("expectedRevision", inventory.revision.toString())
                add("endpoints", JsonArray().apply { local.toSortedMap().forEach { (name, address) -> add(JsonObject().apply { addProperty("serverName", name); addProperty("address", address.first); addProperty("port", address.second) }) } })
            }
            transport.putJson(base.resolve("endpoints"), body.toString(), headers).thenApply { response ->
                check(response.statusCode() == 200 && response.headers().firstValue("Content-Type").orElse("").substringBefore(';').trim() == "application/json")
                decode(response.body()).also(::publish)
            }
        }
    }
    override fun check(request: AdmissionRequest): CompletionStage<AdmissionResult> = refresh().thenCompose { inventory ->
        val name = request.targetServerId
        val endpoint = inventory.endpoints[name]
        if (endpoint == null || !endpoint.present || endpoint.server == null || local()[name] != (endpoint.address to endpoint.port))
            CompletableFuture.completedFuture<AdmissionResult>(AdmissionResult.Denied("ENDPOINT_NOT_BOUND"))
        else request.resolvedTarget(endpoint.server).thenCompose {
            backend.check(AdmissionRequest(request.connectionId, request.transferId, request.transferSequence, endpoint.server, name, endpoint.revision))
        }.thenApply { result ->
            if (result is AdmissionResult.Allowed) result.copy(resolvedServerId = endpoint.server, stillCurrent = {
                !stopped.get() && available.get() && current.get()?.endpoints?.get(name) == endpoint && runCatching { local()[name] == (endpoint.address to endpoint.port) }.getOrDefault(false)
            }) else result
        }.toCompletableFuture()
    }.exceptionally { AdmissionResult.Unavailable("ENDPOINT_STATE_UNAVAILABLE") }
    private fun decode(body: String): Inventory {
        val reader = JsonReader(StringReader(body)).apply { strictness = Strictness.STRICT }
        var nodes = 0
        fun parse(depth: Int): JsonElement {
            check(depth <= 12 && ++nodes <= 2048)
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().also { row -> reader.beginObject(); val keys = mutableSetOf<String>(); while (reader.hasNext()) { val key = reader.nextName(); check(keys.add(key)); row.add(key, parse(depth + 1)) }; reader.endObject() }
                JsonToken.BEGIN_ARRAY -> JsonArray().also { rows -> reader.beginArray(); while (reader.hasNext()) rows.add(parse(depth + 1)); reader.endArray() }
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                JsonToken.NUMBER -> JsonPrimitive(reader.nextString().also { check(Regex("0|[1-9][0-9]*").matches(it)) }.toLong())
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                else -> throw IllegalArgumentException("Invalid endpoint inventory")
            }
        }
        val envelope = parse(0).asJsonObject; check(reader.peek() == JsonToken.END_DOCUMENT && !envelope.has("error")); check(string(envelope, "requestId").isNotBlank())
        val data = envelope.getAsJsonObject("data"); val revision = version(data, "revision")
        val rows = data.getAsJsonArray("endpoints"); check(rows.size() <= 100)
        val endpoints = rows.map { raw ->
            val row = raw.asJsonObject; val name = string(row, "serverName"); check(Regex("[A-Za-z0-9_-]{1,64}").matches(name))
            val id = UUID.fromString(uuid(row, "endpointId")); val address = string(row, "address"); check(Regex("[A-Za-z0-9._:%-]{1,255}").matches(address))
            check(row["port"].isJsonPrimitive && row["port"].asJsonPrimitive.isNumber && Regex("[0-9]{1,5}").matches(row["port"].asString))
            val port = row["port"].asInt; check(port in 1..65535 && row["present"].asJsonPrimitive.isBoolean)
            val server = row["serverId"].let { value -> if (value.isJsonNull) null else uuid(row, "serverId") }
            Endpoint(id, name, address, port, row["present"].asBoolean, version(row, "revision"), server)
        }
        check(endpoints.map { it.name }.toSet().size == endpoints.size && endpoints.map { it.id }.toSet().size == endpoints.size)
        return Inventory(revision, endpoints.associateBy { it.name })
    }
    private fun string(row: JsonObject, key: String): String { check(row[key].isJsonPrimitive && row[key].asJsonPrimitive.isString); return row[key].asString }
    private fun version(row: JsonObject, key: String): Long = string(row, key).also { check(Regex("0|[1-9][0-9]{0,18}").matches(it)) }.toLong()
    private fun uuid(row: JsonObject, key: String): String = string(row, key).also { check(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(it)) }
    override fun close() { stopped.set(true); available.set(false); current.set(null); worker.shutdownNow() }
}
