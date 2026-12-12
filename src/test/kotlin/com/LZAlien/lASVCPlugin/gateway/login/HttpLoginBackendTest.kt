package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.AdmissionRequest
import com.LZAlien.lASVCPlugin.gateway.AdmissionResult
import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HttpLoginBackendTest {
    private val now = Instant.parse("2026-10-27T00:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val attempt = "019a0000-0000-7000-8000-000000000001"
    private val connection = "019a0000-0000-7000-8000-000000000002"
    private val transfer = "019a0000-0000-7000-8000-000000000004"
    private val target = "019a0000-0000-7000-8000-000000000005"
    private val admission = AdmissionRequest(connection, transfer, 7, target)
    private val admissionPath = "/api/v1/gateway/connections/$connection/admissions"
    private val native = UUID.randomUUID()
    private val token = "019a0000-0000-7000-8000-000000000003." + "q".repeat(43)
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val transport = GatewayHttpTransport(Duration.ofMillis(1500))
    private val paths = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<JsonObject>()
    private val traps = AtomicInteger()
    @Volatile private var response: (String, JsonObject) -> Pair<Int, ByteArray> =
        { _, body -> 200 to body.toString().toByteArray() }
    @Volatile private var mediaType = "application/json"
    @Volatile private var expectedAdmission = admission
    private var arrived: CountDownLatch? = null
    private var release: CountDownLatch? = null
    private val backend: HttpLoginBackend
    init {
        server.executor = executor
        server.createContext("/api/v1/gateway/") { exchange -> handle(exchange) }
        server.createContext("/trap") { exchange -> traps.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close() }
        server.start()
        backend = HttpLoginBackend(URI.create("http://127.0.0.1:${server.address.port}/api/v1/gateway/"), GatewayServiceCredential(token), transport, clock)
    }
    @AfterEach fun stop() { release?.countDown(); transport.shutdown(); server.stop(0); executor.shutdownNow() }

    @Test fun `actual HTTP adapter covers independent outcome registration read and both close references`() {
        val selected = backend.decideAttempt(AttemptRequest(UUID.randomUUID(), native, hello())).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(attempt, selected.attemptId); assertEquals(AuthenticationMode.OFFLINE, selected.mode)
        val identity = NativeIdentity(native, 1, AuthenticationMode.OFFLINE, RoutingRules.offlineUuid("W09Client"), "W09Client")
        val recorded = backend.recordOutcome(OutcomeRequest(UUID.randomUUID(), attempt, identity)).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(native, recorded.nativeHandle)
        val registered = backend.registerConnection(RegistrationRequest(UUID.randomUUID(), attempt, identity, EffectiveIdentity(identity.uuid, identity.exactName, identity.mode))).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(connection, registered.connectionId); assertEquals(ConfirmationRequirement.BIND_IDENTITY, registered.confirmation)
        val read = backend.readConnection(ConnectionRead(UUID.randomUUID(), connection)).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(RemoteConnectionState.AWAITING_CONFIRMATION, read.state); assertFalse(read.offlineSessionReady)
        backend.endConnection(EndConnectionRequest(UUID.randomUUID(), connection, native, "NATIVE_CHANNEL_CLOSED")).toCompletableFuture().get(3, TimeUnit.SECONDS)
        backend.endNativeConnection(NativeConnectionEnd(UUID.randomUUID(), native, "NATIVE_CHANNEL_CLOSED")).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(6, paths.size); assertTrue(paths.any { it.endsWith("native-connections/$native/end") })
        assertTrue(requests.none { it.toString().contains(token) }); assertFalse(GatewayServiceCredential(token).toString().contains(token)); assertFalse(backend.toString().contains(token))
    }
    @Test fun `wrong receipt references and lossy sequence numbers cannot acknowledge native identity`() {
        val identity = NativeIdentity(native, 1, AuthenticationMode.OFFLINE, RoutingRules.offlineUuid("W09Client"), "W09Client")
        val corruptions = listOf<(JsonObject) -> Unit>(
            { it.addProperty("operationId", UUID.randomUUID().toString()) },
            { it.addProperty("nativeHandle", UUID.randomUUID().toString()) },
            { it.addProperty("attemptId", UUID.randomUUID().toString()) },
            { it.addProperty("nativeSequence", "1") },
            { it.add("nativeSequence", JsonParser.parseString("18446744073709551617")) },
            { it.add("nativeSequence", JsonParser.parseString("1.0")) },
        )
        for (corrupt in corruptions) {
            response = { _, envelope -> corrupt(envelope.getAsJsonObject("data")); 200 to envelope.toString().toByteArray() }
            assertFailure("INVALID_BACKEND_RESPONSE") { backend.recordOutcome(OutcomeRequest(UUID.randomUUID(), attempt, identity)).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        }
    }
    @Test fun `duplicate JSON fields and oversized or malformed UTF8 are refused without raw body errors`() {
        val bad = listOf<(JsonObject) -> ByteArray>(
            { it.toString().replace("\"requestId\":\"fixture\"", "\"requestId\":\"one\",\"requestId\":\"fixture\"").toByteArray() },
            { "x".repeat(70000).toByteArray() },
            { byteArrayOf(0xc3.toByte(), 0x28) },
        )
        for (body in bad) {
            response = { _, envelope -> 201 to body(envelope) }
            assertThrows(Exception::class.java) { backend.decideAttempt(AttemptRequest(UUID.randomUUID(), native, hello())).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        }
        assertEquals(3, paths.size)
    }
    @Test fun `redirects cannot send credentials to another route and backend failures stay explicit`() {
        response = { _, envelope -> 302 to envelope.toString().toByteArray() }
        assertThrows(Exception::class.java) {
            backend.readConnection(ConnectionRead(UUID.randomUUID(), connection)).toCompletableFuture()
                .get(3, TimeUnit.SECONDS)
        }
        assertInstanceOf(AdmissionResult.Unavailable::class.java, checkAdmission())
        assertEquals(0, traps.get())
        assertEquals(listOf("/api/v1/gateway/connections/$connection", admissionPath), paths)
        response = { _, _ -> 503 to "{\"requestId\":\"fixture\",\"error\":{\"code\":\"PROFILE_LOOKUP_UNAVAILABLE\",\"message\":\"not echoed\"}}".toByteArray() }
        assertFailure("PROFILE_LOOKUP_UNAVAILABLE") { backend.decideAttempt(AttemptRequest(UUID.randomUUID(), native, hello())).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        assertEquals(3, paths.size)
    }
    @Test fun `native end returns immediately while the HTTP receipt is independently held`() {
        arrived = CountDownLatch(1); release = CountDownLatch(1)
        val result = backend.endNativeConnection(NativeConnectionEnd(UUID.randomUUID(), native, "NATIVE_CHANNEL_CLOSED")).toCompletableFuture()
        assertTrue(arrived!!.await(2, TimeUnit.SECONDS)); assertFalse(result.isDone)
        release!!.countDown(); result.get(3, TimeUnit.SECONDS)
    }
    @Test fun `challenge HTTP returns first secret and metadata replay without secret reuse`() {
        val offer = backend.issueChallenge(ChallengeRequest(UUID.randomUUID(), connection, null)).toCompletableFuture().get()
        assertNotNull(offer.link); assertEquals(ConfirmationRequirement.BIND_IDENTITY, offer.purpose)
        response = { _, envelope -> envelope.getAsJsonObject("data").apply { add("confirmationUrl", JsonNull.INSTANCE); addProperty("secretDelivery", "ALREADY_DELIVERED") }; 201 to envelope.toString().toByteArray() }
        assertNull(backend.issueChallenge(ChallengeRequest(UUID.randomUUID(), connection, null)).toCompletableFuture().get().link)
        assertEquals(2, paths.size)
    }
    @Test
    fun `direct admission checks the registered connection again rather than caching an allow`() {
        val allowed = assertInstanceOf(AdmissionResult.Allowed::class.java, checkAdmission())
        assertEquals(attempt, allowed.decisionId)
        assertEquals(now.plusSeconds(1), allowed.expiresAt)
        assertEquals(0L, allowed.executionVersion)
        assertEquals(
            JsonParser.parseString("""{"transferId":"$transfer","transferSequence":7,"targetServerId":"$target"}"""),
            requests.single(),
        )
        response = { _, envelope ->
            envelope.getAsJsonObject("data").apply {
                addProperty("decision", "DENY")
                addProperty("reasonCode", "SERVER_BANNED")
            }
            200 to envelope.toString().encodeToByteArray()
        }
        val nextTransfer = "019a0000-0000-7000-8000-000000000006"
        val next = AdmissionRequest(connection, nextTransfer, 8, target)
        expectedAdmission = next
        assertEquals(AdmissionResult.Denied("SERVER_BANNED"), checkAdmission(next))
        assertEquals(listOf(admissionPath, admissionPath), paths)
        assertEquals(
            JsonParser.parseString("""{"transferId":"$nextTransfer","transferSequence":8,"targetServerId":"$target"}"""),
            requests.last(),
        )
    }

    @Test
    fun `named endpoint admission requires the requested binding name server and revision`() {
        val selected = AdmissionRequest(connection, transfer, 7, target, "game-a", 12)
        expectedAdmission = selected
        assertInstanceOf(AdmissionResult.Allowed::class.java, checkAdmission(selected))
        val expected = """
            {"transferId":"$transfer","transferSequence":7,"targetServerName":"game-a","endpointRevision":"12"}
        """.trimIndent()
        assertEquals(JsonParser.parseString(expected), requests.single())
        val mismatches = mapOf("targetServerName" to "game-b", "targetServerId" to attempt, "endpointRevision" to "13")
        for ((field, wrongValue) in mismatches) {
            response = { _, envelope ->
                envelope.getAsJsonObject("data").addProperty(field, wrongValue)
                200 to envelope.toString().encodeToByteArray()
            }
            assertEquals(AdmissionResult.Unavailable("INVALID_BACKEND_RESPONSE"), checkAdmission(selected), field)
        }
    }

    @Test
    fun `direct admission rejects contradictory references obsolete decisions and malformed allow envelopes`() {
        val changes = listOf<Pair<String, (JsonObject) -> ByteArray>>(
            "wrong connection" to changeAdmission { addProperty("connectionId", attempt) },
            "wrong transfer" to changeAdmission { addProperty("transferId", attempt) },
            "wrong target" to changeAdmission { addProperty("targetServerId", attempt) },
            "wrong sequence" to changeAdmission { addProperty("transferSequence", 6) },
            "text sequence" to changeAdmission { addProperty("transferSequence", "7") },
            "expired" to changeAdmission { addProperty("expiresAt", now.toString()) },
            "future-dated" to changeAdmission { addProperty("issuedAt", now.plusMillis(1).toString()) },
            "missing execution version" to changeAdmission { remove("executionVersion") },
            "numeric execution version" to changeAdmission { addProperty("executionVersion", 1) },
            "missing authorization revision" to changeAdmission { remove("authorizationRevision") },
            "unknown decision" to changeAdmission { addProperty("decision", "WAITING_BACKEND") },
            "non-object envelope" to { "true".encodeToByteArray() },
            "trailing JSON" to { (it.toString() + " {}").encodeToByteArray() },
            "duplicate decision" to {
                it.toString().replace("\"decision\":\"ALLOW\"", "\"decision\":\"DENY\",\"decision\":\"ALLOW\"")
                    .encodeToByteArray()
            },
        )
        for ((label, change) in changes) {
            response = { _, envelope -> 200 to change(envelope) }
            assertEquals(AdmissionResult.Unavailable("INVALID_BACKEND_RESPONSE"), checkAdmission(), label)
        }
    }

    @Test
    fun `direct admission cannot use an allow conveyed with an error status or wrong media type`() {
        response = { _, envelope -> 503 to envelope.toString().encodeToByteArray() }
        assertInstanceOf(AdmissionResult.Unavailable::class.java, checkAdmission())
        mediaType = "text/html"
        response = { _, envelope -> 200 to envelope.toString().encodeToByteArray() }
        assertEquals(AdmissionResult.Unavailable("INVALID_BACKEND_RESPONSE"), checkAdmission())
    }

    @Test
    fun `oversized or unfinished HTTP bodies cannot authorize a transfer`() {
        response = { _, _ -> 200 to " ".repeat(65_537).encodeToByteArray() }
        assertEquals(AdmissionResult.Unavailable("GATEWAY_BACKEND_UNAVAILABLE"), checkAdmission())
        val bodyStarted = CountDownLatch(1)
        val releaseBody = CountDownLatch(1).also { release = it }
        server.createContext(admissionPath) { exchange ->
            exchange.use {
                it.requestBody.readAllBytes()
                it.responseHeaders.add("Content-Type", "application/json")
                it.sendResponseHeaders(200, 0)
                try {
                    it.responseBody.write('{'.code)
                    it.responseBody.flush()
                    bodyStarted.countDown()
                    releaseBody.await(3, TimeUnit.SECONDS)
                } catch (_: java.io.IOException) {
                    // The bounded client can close the exchange while the fixture holds the response.
                }
            }
        }
        val pending = backend.check(admission).toCompletableFuture()
        assertTrue(bodyStarted.await(2, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Unavailable("GATEWAY_BACKEND_UNAVAILABLE"), pending.get(3, TimeUnit.SECONDS))
    }
    @Test fun `execution HTTP binds decimal floors and exact owner ACK without inventing an operation key`() {
        val command = backend.pollExecution(Duration.ofMillis(500), 2).toCompletableFuture().get(3, TimeUnit.SECONDS).single()
        assertEquals(1L, command.executionVersion); assertEquals(native, command.nativeHandle)
        val ack = ExecutionAck(connection, native, 1, "FENCED", null, null, true)
        backend.acknowledgeExecution(command, ack).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(setOf("connectionId", "nativeHandle", "executionVersion", "outcome", "activeTargetServerId", "activeExecutionVersion", "oldTransfersSettled"), requests.last().keySet())
        assertTrue(requests.last()["executionVersion"].asJsonPrimitive.isString); assertEquals(2, paths.size)
        response = { _, envelope -> envelope.getAsJsonObject("data").addProperty("commandId", UUID.randomUUID().toString()); 200 to envelope.toString().toByteArray() }
        assertFailure("INVALID_BACKEND_RESPONSE") { backend.acknowledgeExecution(command, ack).toCompletableFuture().get(3, TimeUnit.SECONDS) }; assertEquals(3, paths.size)
    }
    @Test fun `execution polling refuses malformed versions global target contradictions and duplicate command IDs`() {
        val changes = listOf<(JsonObject) -> Unit>(
            { it.getAsJsonArray("commands")[0].asJsonObject.addProperty("executionVersion", 1) },
            { it.getAsJsonArray("commands")[0].asJsonObject.addProperty("executionVersion", "9223372036854775808") },
            { it.getAsJsonArray("commands")[0].asJsonObject.addProperty("action", "END_CONNECTION") },
            { it.getAsJsonArray("commands").add(it.getAsJsonArray("commands")[0].deepCopy()) },
        )
        for (change in changes) { response = { _, envelope -> change(envelope.getAsJsonObject("data")); 200 to envelope.toString().toByteArray() }; assertFailure("INVALID_BACKEND_RESPONSE") { backend.pollExecution(Duration.ZERO, 2).toCompletableFuture().get(3, TimeUnit.SECONDS) } }
    }
    @Test fun `physical closure lookup requires independent accepted exact handle evidence`() {
        assertTrue(backend.physicalClosure(native).toCompletableFuture().get(3, TimeUnit.SECONDS))
        response = { _, envelope -> envelope.getAsJsonObject("data").apply { addProperty("state", "UNKNOWN"); add("acceptedAt", JsonNull.INSTANCE) }; 200 to envelope.toString().toByteArray() }
        assertFalse(backend.physicalClosure(native).toCompletableFuture().get(3, TimeUnit.SECONDS))
        for (state in listOf("ENDED", "PHYSICAL_CLOSED")) {
            response = { _, envelope -> envelope.getAsJsonObject("data").apply { addProperty("state", state); addProperty("nativeHandle", UUID.randomUUID().toString()) }; 200 to envelope.toString().toByteArray() }
            assertFailure("INVALID_BACKEND_RESPONSE") { backend.physicalClosure(native).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        }
    }
    @Test fun `challenge secret shape reference delivery disposition and expiry are checked before presentation`() {
        val corruptions = listOf<(JsonObject) -> Unit>(
            { it.addProperty("confirmationUrl", "https://confirmation.invalid/minecraft-confirm#token=$token") },
            { it.addProperty("confirmationUrl", "https://confirmation.invalid/minecraft-confirm?token=secret") },
            { it.addProperty("secretDelivery", "ALREADY_DELIVERED") },
            { it.addProperty("purpose", "NONE") },
            { it.addProperty("expiresAt", now.plusSeconds(301).toString()) },
            { it.addProperty("exactName", "bad name") },
        )
        for (corrupt in corruptions) {
            response = { _, envelope -> corrupt(envelope.getAsJsonObject("data")); 201 to envelope.toString().toByteArray() }
            assertFailure("INVALID_BACKEND_RESPONSE") { backend.issueChallenge(ChallengeRequest(UUID.randomUUID(), connection, null)).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        }
    }
    @Test fun `expired pending state and unsafe credential URI configuration are rejected`() {
        response = { _, envelope -> envelope.getAsJsonObject("data").addProperty("expiresAt", now.minusSeconds(1).toString()); 200 to envelope.toString().toByteArray() }
        assertFailure("INVALID_BACKEND_RESPONSE") { backend.readConnection(ConnectionRead(UUID.randomUUID(), connection)).toCompletableFuture().get(3, TimeUnit.SECONDS) }
        assertThrows(IllegalArgumentException::class.java) { GatewayServiceCredential(token + "\r\nOther: value") }
        assertThrows(IllegalArgumentException::class.java) { AdmissionRequest("../other", transfer, 7, target) }
        assertThrows(IllegalArgumentException::class.java) {
            AdmissionRequest(connection, transfer, 9_007_199_254_740_992L, target)
        }
        assertThrows(IllegalArgumentException::class.java) { HttpLoginBackend(URI.create("https://user:pass@example.org/api/"), GatewayServiceCredential(token), transport, clock) }
        assertThrows(IllegalArgumentException::class.java) { HttpLoginBackend(URI.create("http://example.org/api/"), GatewayServiceCredential(token), transport, clock) }
    }
    @Test fun `confirmed connection state remains valid after its pending deadline`() {
        response = { _, envelope ->
            envelope.getAsJsonObject("data").apply {
                addProperty("state", "IDENTITY_CONFIRMED")
                addProperty("offlineSessionReady", true)
                addProperty("expiresAt", now.minusSeconds(1).toString())
            }
            200 to envelope.toString().toByteArray()
        }
        val state = backend.readConnection(ConnectionRead(UUID.randomUUID(), connection)).toCompletableFuture().get(3, TimeUnit.SECONDS)
        assertEquals(RemoteConnectionState.IDENTITY_CONFIRMED, state.state)
        assertEquals(true, state.offlineSessionReady)
    }
    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path; paths.add(path)
        try {
            assertEquals("Bearer $token", exchange.requestHeaders.getFirst("Authorization"))
            val input = if (exchange.requestMethod == "GET") JsonObject() else JsonParser.parseString(exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)).asJsonObject
            requests.add(input)
            val execution = path.contains("/execution-commands")
            val operation = if (execution) null else if (exchange.requestMethod == "GET") exchange.requestHeaders.getFirst("X-Operation-Id") else (input["operationId"] ?: input["transferId"]).asString
            if (exchange.requestMethod != "GET" && !execution) assertEquals(operation, exchange.requestHeaders.getFirst("Idempotency-Key"))
            val data = JsonObject().apply { addProperty("operationId", operation) }
            var expected = 200
            when {
                path.endsWith("/closure") -> { data.addProperty("nativeHandle", native.toString()); data.addProperty("state", "PHYSICAL_CLOSED"); data.addProperty("acceptedAt", now.toString()) }
                path.endsWith("/execution-commands") -> {
                    data.remove("operationId"); val command = JsonObject().apply { addProperty("commandId", attempt); addProperty("connectionId", connection); addProperty("nativeHandle", native.toString()); addProperty("targetServerId", "019a0000-0000-7000-8000-000000000009"); addProperty("executionVersion", "1"); addProperty("action", "FENCE_TARGET"); addProperty("reasonCode", "WHITELIST_ACCESS_ENDED"); addProperty("createdAt", now.toString()) }
                    data.add("commands", com.google.gson.JsonArray().apply { add(command) })
                }
                execution && path.endsWith("/ack") -> { data.addProperty("commandId", attempt); data.addProperty("executionVersion", "1"); data.addProperty("state", "APPLIED"); data.addProperty("outcome", "FENCED") }
                path.endsWith("/admissions") -> {
                    assertEquals("POST", exchange.requestMethod)
                    assertEquals(admissionPath, path)
                    val selected = expectedAdmission
                    assertEquals(selected.transferId, exchange.requestHeaders.getFirst("Idempotency-Key"))
                    data.addProperty("connectionId", selected.connectionId)
                    data.addProperty("transferId", selected.transferId)
                    data.addProperty("transferSequence", selected.transferSequence)
                    data.addProperty("targetServerId", selected.targetServerId)
                    if (selected.targetServerName != null) {
                        data.addProperty("targetServerName", selected.targetServerName)
                        data.addProperty("endpointRevision", selected.endpointRevision.toString())
                    }
                    data.addProperty("decisionId", attempt)
                    data.addProperty("decision", "ALLOW")
                    data.add("reasonCode", JsonNull.INSTANCE)
                    data.addProperty("executionVersion", "0")
                    data.addProperty("authorizationRevision", "a".repeat(64))
                    data.addProperty("issuedAt", now.toString())
                    data.addProperty("expiresAt", now.plusSeconds(1).toString())
                }
                path.endsWith("/challenges") -> {
                    expected = 201; data.addProperty("connectionId", connection); data.addProperty("challengeId", attempt); data.addProperty("purpose", "BIND_IDENTITY")
                    data.addProperty("mode", "OFFLINE"); data.addProperty("exactName", "W09Client"); data.addProperty("expiresAt", now.plusSeconds(300).toString())
                    data.addProperty("confirmationUrl", "https://confirmation.invalid/minecraft-confirm#token=$attempt.${"x".repeat(43)}"); data.addProperty("secretDelivery", "FIRST_DELIVERY")
                }
                path.endsWith("/login-attempts") -> {
                    expected = 201; data.addProperty("gatewayConnectionId", input["gatewayConnectionId"].asString); data.addProperty("attemptId", attempt)
                    data.addProperty("exactName", "W09Client"); data.addProperty("routingMethod", "LEGACY_NAME"); data.addProperty("selectedMode", "OFFLINE")
                    data.add("expectedPremiumUuid", JsonNull.INSTANCE); data.addProperty("issuedAt", now.toString()); data.addProperty("expiresAt", now.plusSeconds(10).toString())
                }
                path.endsWith("/outcome") -> { data.addProperty("attemptId", attempt); data.addProperty("nativeHandle", native.toString()); data.addProperty("nativeSequence", 1) }
                path.endsWith("/connections") -> {
                    expected = 201; data.addProperty("attemptId", attempt); data.addProperty("nativeHandle", native.toString()); data.addProperty("connectionId", connection)
                    data.addProperty("mode", "OFFLINE"); data.addProperty("effectiveUuid", RoutingRules.offlineUuid("W09Client").toString()); data.addProperty("confirmationRequirement", "BIND_IDENTITY"); data.addProperty("stateVersion", "1")
                }
                path.endsWith("/end") -> { data.addProperty("nativeHandle", native.toString()); data.addProperty("connectionId", connection); data.addProperty("state", "ENDED") }
                else -> { data.addProperty("nativeHandle", native.toString()); data.addProperty("connectionId", connection); data.addProperty("stateVersion", "1"); data.addProperty("state", "AWAITING_CONFIRMATION"); data.addProperty("offlineSessionReady", false); data.addProperty("expiresAt", now.plusSeconds(30).toString()) }
            }
            val envelope = JsonObject().apply { addProperty("requestId", "fixture"); add("data", data) }
            val (overrideStatus, bytes) = response(path, envelope)
            val status = if (overrideStatus == 200) expected else overrideStatus
            arrived?.countDown(); release?.await(2, TimeUnit.SECONDS)
            exchange.responseHeaders.add("Content-Type", mediaType)
            if (status == 302) exchange.responseHeaders.add("Location", "/trap")
            exchange.sendResponseHeaders(status, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        } catch (_: java.io.IOException) { exchange.close() }
    }
    private fun checkAdmission(request: AdmissionRequest = admission): AdmissionResult =
        backend.check(request).toCompletableFuture().get(3, TimeUnit.SECONDS)

    private fun changeAdmission(change: JsonObject.() -> Unit): (JsonObject) -> ByteArray = { envelope ->
        envelope.getAsJsonObject("data").change()
        envelope.toString().encodeToByteArray()
    }

    private fun hello() = LoginHello("W09Client", 758, 758, UuidSource.ABSENT, null)
    private fun assertFailure(expected: String, work: () -> Unit) {
        val failure = assertThrows(Exception::class.java, work)
        var cause: Throwable = failure
        while (cause.cause != null && cause !is LoginFailure) cause = cause.cause!!
        assertEquals(expected, (cause as LoginFailure).reasonCode)
    }
}
