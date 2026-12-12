package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.*
import com.LZAlien.lASVCPlugin.gateway.login.*
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class GatewayEndpointDiscoveryTest {
    private val gateway = UUID.randomUUID()
    private val endpoint = UUID.randomUUID()
    private val business = UUID.randomUUID().toString()
    private val inventory = AtomicReference("""{"requestId":"fixture","data":{"revision":"0","endpoints":[]}}""")
    private fun body(revision: Long, binding: String? = business) = """{"requestId":"fixture","data":{"revision":"$revision","endpoints":[{"endpointId":"$endpoint","serverName":"game","address":"127.0.0.1","port":25566,"present":true,"revision":"$revision","serverId":${binding?.let { "\"$it\"" } ?: "null"}}]}}"""
    private fun proxy(address: AtomicReference<InetSocketAddress>): ProxyServer {
        val target = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RegisteredServer::class.java)) { _, method, _ ->
            if (method.name == "getServerInfo") ServerInfo("game", address.get()) else null
        } as RegisteredServer
        fun waiting(name: String) = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RegisteredServer::class.java)) { _, method, _ ->
            if (method.name == "getServerInfo") ServerInfo(name, InetSocketAddress("127.0.0.1", 25568)) else null
        } as RegisteredServer
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ProxyServer::class.java)) { _, method, _ ->
            if (method.name == "getAllServers") listOf(target, waiting("waiting"), waiting("waiting-alias")) else null
        } as ProxyServer
    }
    @Test fun `discovery uploads actual Velocity targets without granting unbound endpoint and resolves bound admission`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val uploaded = CompletableFuture<String>()
        server.createContext("/api/v1/gateway/endpoints") { exchange ->
            assertEquals("Bearer $gateway.${"a".repeat(43)}", exchange.requestHeaders.getFirst("Authorization"))
            if (exchange.requestMethod == "PUT") {
                uploaded.complete(exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)); inventory.set(body(1, null))
            }
            val bytes = inventory.get().toByteArray(); exchange.responseHeaders.set("Content-Type", "application/json"); exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val transport = GatewayHttpTransport(Duration.ofSeconds(2))
        val addresses = AtomicReference(InetSocketAddress("127.0.0.1", 25566))
        val requests = mutableListOf<AdmissionRequest>()
        val backend = TargetAdmission { request -> requests.add(request); CompletableFuture.completedFuture(AdmissionResult.Allowed("decision", Instant.now().plusSeconds(30), 0)) }
        val discovery = GatewayEndpointDiscovery(proxy(addresses), URI("http://127.0.0.1:${server.address.port}/api/v1/gateway/"), GatewayServiceCredential("$gateway.${"a".repeat(43)}"), transport, backend, "waiting", InetSocketAddress("127.0.0.1", 25568))
        try {
            val request = AdmissionRequest("connection", UUID.randomUUID().toString(), 1, "game")
            assertEquals(AdmissionResult.Denied("ENDPOINT_NOT_BOUND"), discovery.check(request).toCompletableFuture().get(3, TimeUnit.SECONDS))
            val sent = JsonParser.parseString(uploaded.get()).asJsonObject
            assertEquals("0", sent["expectedRevision"].asString)
            assertEquals(setOf("game"), discovery.names())
            assertEquals(1, sent.getAsJsonArray("endpoints").size())
            assertEquals("game", sent.getAsJsonArray("endpoints")[0].asJsonObject["serverName"].asString)
            assertTrue(requests.isEmpty())
            inventory.set(body(2))
            val waitingRequest = AdmissionRequest("connection", UUID.randomUUID().toString(), 2, "waiting")
            assertEquals(AdmissionResult.Denied("ENDPOINT_NOT_BOUND"), discovery.check(waitingRequest).toCompletableFuture().get(3, TimeUnit.SECONDS))
            val allowed = discovery.check(request).toCompletableFuture().get(3, TimeUnit.SECONDS) as AdmissionResult.Allowed
            assertEquals(business, requests.single().targetServerId); assertEquals("game", requests.single().targetServerName); assertEquals(2L, requests.single().endpointRevision)
            assertEquals(business, allowed.resolvedServerId); assertTrue(allowed.stillCurrent())
            addresses.set(InetSocketAddress("127.0.0.1", 25567)); assertFalse(allowed.stillCurrent())
        } finally { discovery.close(); transport.shutdown(); server.stop(0) }
    }
    @Test fun `new endpoint revision fences held allow and malformed inventory never invokes admission`() {
        inventory.set(body(1))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/gateway/endpoints") { exchange ->
            val bytes = inventory.get().toByteArray(); exchange.responseHeaders.set("Content-Type", "application/json"); exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start(); val transport = GatewayHttpTransport(Duration.ofSeconds(2)); val held = CompletableFuture<AdmissionResult>(); var calls = 0
        val discovery = GatewayEndpointDiscovery(proxy(AtomicReference(InetSocketAddress("127.0.0.1", 25566))), URI("http://127.0.0.1:${server.address.port}/api/v1/gateway/"), GatewayServiceCredential("$gateway.${"a".repeat(43)}"), transport, TargetAdmission { calls++; held }, "waiting", InetSocketAddress("127.0.0.1", 25568))
        try {
            val request = AdmissionRequest("connection", UUID.randomUUID().toString(), 1, "game")
            val first = discovery.check(request).toCompletableFuture()
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3); while (calls == 0 && System.nanoTime() < until) Thread.sleep(5)
            assertEquals(1, calls); inventory.set(body(2, UUID.randomUUID().toString()))
            val second = discovery.check(request).toCompletableFuture()
            val next = System.nanoTime() + TimeUnit.SECONDS.toNanos(3); while (calls < 2 && System.nanoTime() < next) Thread.sleep(5)
            assertEquals(2, calls); held.complete(AdmissionResult.Allowed("held", Instant.now().plusSeconds(30), 0))
            assertFalse((first.get(3, TimeUnit.SECONDS) as AdmissionResult.Allowed).stillCurrent())
            assertTrue((second.get(3, TimeUnit.SECONDS) as AdmissionResult.Allowed).stillCurrent())
            inventory.set("""{"requestId":"fixture","data":{"revision":"3","endpoints":[{}]}}""")
            assertTrue(discovery.check(request).toCompletableFuture().get(3, TimeUnit.SECONDS) is AdmissionResult.Unavailable)
            assertEquals(2, calls)
            inventory.set(body(3).replace("\"revision\":\"3\"", "\"revision\":\"2\",\"revision\":\"3\""))
            assertTrue(discovery.check(request).toCompletableFuture().get(3, TimeUnit.SECONDS) is AdmissionResult.Unavailable)
            assertEquals(2, calls)
        } finally { discovery.close(); transport.shutdown(); server.stop(0) }
    }
}
