package com.LZAlien.lASVCPlugin.gateway

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AdmissionHttpTest {
    private lateinit var server: HttpServer
    private val executor = Executors.newCachedThreadPool()
    private val transports = mutableListOf<GatewayHttpTransport>()
    private val now = Instant.parse("2026-10-01T00:00:00Z")
    private val request = AdmissionRequest("conn-1", "transfer-1", 3, "survival")
    private val base: URI get() = URI.create("http://127.0.0.1:${server.address.port}/api/v1/gateway")

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
    }

    @AfterEach
    fun stop() {
        transports.forEach { it.shutdown() }
        server.stop(0)
        executor.shutdownNow()
    }

    private fun transport(timeout: Duration = Duration.ofSeconds(2), limit: Int = 65_536) =
        GatewayHttpTransport(timeout, limit).also { transports += it }

    private fun client(transport: GatewayHttpTransport = transport()) = LasLogAdmissionClient(
        base, mapOf("Authorization" to "Bearer test-service-secret"), transport, Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun response(
        decision: String = "ALLOW",
        connection: String = request.connectionId,
        transfer: String = request.transferId,
        target: String = request.targetServerId,
        sequence: String = "3",
        issuedAt: Instant = now.minusSeconds(1),
        expiresAt: Instant = now.plusSeconds(5),
    ): String = """
        {"requestId":"req-1","data":{
          "decision":"$decision","decisionId":"decision-1","connectionId":"$connection",
          "transferId":"$transfer","transferSequence":$sequence,"targetServerId":"$target",
          "authorizationRevision":"revision-1","reasonCode":"SERVER_BANNED",
          "issuedAt":"$issuedAt","expiresAt":"$expiresAt"
        }}
    """.trimIndent()

    private fun HttpExchange.reply(body: String, code: Int = 200, contentType: String = "application/json") {
        responseHeaders.add("Content-Type", contentType)
        val bytes = body.toByteArray(Charsets.UTF_8)
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    @Test
    fun `sends scoped request and authenticates every transfer without caching decisions`() {
        val calls = AtomicInteger()
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.createContext("/api/v1/gateway/connections/conn-1/admissions") { exchange ->
            seen += exchange.requestMethod + " " + exchange.requestURI.path
            seen += exchange.requestHeaders.getFirst("Authorization")
            seen += exchange.requestHeaders.getFirst("Idempotency-Key")
            seen += exchange.requestBody.bufferedReader().use { it.readText() }
            exchange.reply(response(if (calls.incrementAndGet() == 1) "ALLOW" else "DENY"))
        }
        val client = client()
        assertInstanceOf(AdmissionResult.Allowed::class.java, client.check(request).get(3, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Denied("SERVER_BANNED"), client.check(request).get(3, TimeUnit.SECONDS))
        assertEquals(2, calls.get())
        assertEquals("POST /api/v1/gateway/connections/conn-1/admissions", seen[0])
        assertEquals("Bearer test-service-secret", seen[1])
        assertEquals("transfer-1", seen[2])
        val body = JsonParser.parseString(seen[3]).asJsonObject
        assertEquals("survival", body["targetServerId"].asString)
        assertEquals(3, body["transferSequence"].asInt)
        assertFalse(body.has("uuid"))
        assertFalse(body.has("principalId"))
        assertFalse(body.has("joinPass"))
    }

    @Test
    fun `rejects allows for another connection transfer target or sequence`() {
        val payloads = listOf(
            response(connection = "old-connection"), response(transfer = "old-transfer"),
            response(target = "creative"), response(sequence = "2"), response(sequence = "\"3\""),
        )
        val index = AtomicInteger()
        server.createContext("/") { it.reply(payloads[index.getAndIncrement()]) }
        val client = client()
        repeat(payloads.size) {
            assertEquals(AdmissionResult.Unavailable("INVALID_RESPONSE"), client.check(request).get(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `expired or future dated allows cannot authorize a connection`() {
        val index = AtomicInteger()
        server.createContext("/") {
            it.reply(if (index.getAndIncrement() == 0) response(expiresAt = now)
                else response(issuedAt = now.plusSeconds(1)))
        }
        val client = client()
        assertEquals(AdmissionResult.Unavailable("ADMISSION_EXPIRED"), client.check(request).get(3, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Unavailable("INVALID_RESPONSE"), client.check(request).get(3, TimeUnit.SECONDS))
    }

    @Test
    fun `HTTP errors content type malformed JSON and unknown decisions fail closed`() {
        val calls = AtomicInteger()
        server.createContext("/") { exchange ->
            when (calls.getAndIncrement()) {
                0 -> exchange.reply(response(), 503)
                1 -> exchange.reply(response(), contentType = "text/html")
                2 -> exchange.reply("true")
                3 -> exchange.reply(response() + " {}")
                4 -> exchange.reply(response(decision = "WAITING_BACKEND"))
                else -> exchange.reply(response().replace("\"authorizationRevision\":\"revision-1\",", ""))
            }
        }
        val client = client()
        val expected = listOf("HTTP_503", "INVALID_CONTENT_TYPE", "INVALID_RESPONSE", "INVALID_RESPONSE", "INVALID_DECISION", "INVALID_RESPONSE")
        expected.forEach { assertEquals(AdmissionResult.Unavailable(it), client.check(request).get(3, TimeUnit.SECONDS)) }
    }

    @Test
    fun `never follows redirect with service credential`() {
        val redirected = AtomicInteger()
        server.createContext("/api/") {
            it.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/elsewhere")
            it.reply("redirect", 302)
        }
        server.createContext("/elsewhere") { redirected.incrementAndGet(); it.reply(response()) }
        assertEquals(AdmissionResult.Unavailable("HTTP_302"), client().check(request).get(3, TimeUnit.SECONDS))
        assertEquals(0, redirected.get())
    }

    @Test
    fun `response size limit and slow body timeout fail closed`() {
        val heldBody = CountDownLatch(1)
        val index = AtomicInteger()
        server.createContext("/") { exchange ->
            if (index.getAndIncrement() == 0) exchange.reply(" ".repeat(1_024))
            else {
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, 0)
                try {
                    exchange.responseBody.write("{".toByteArray())
                    exchange.responseBody.flush()
                    heldBody.await(2, TimeUnit.SECONDS)
                } finally { exchange.close() }
            }
        }
        val client = client(transport(Duration.ofMillis(300), 256))
        assertEquals(AdmissionResult.Unavailable("REQUEST_FAILED"), client.check(request).get(2, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Unavailable("REQUEST_FAILED"), client.check(request).get(2, TimeUnit.SECONDS))
        heldBody.countDown()
    }

    @Test
    fun `credential transport rejects remote HTTP unsafe identifiers and lossy sequences`() {
        assertThrows(IllegalArgumentException::class.java) {
            LasLogAdmissionClient(URI("http://example.com/api/v1/gateway"), mapOf("Authorization" to "secret"), transport())
        }
        assertThrows(IllegalArgumentException::class.java) {
            LasLogAdmissionClient(base, mapOf("Idempotency-Key" to "fixed"), transport())
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdmissionRequest("../other", "t", 1, "s")
        }
        assertThrows(IllegalArgumentException::class.java) { AdmissionRequest("c", "t", 9_007_199_254_740_992L, "s") }
    }

    @Test
    fun `legacy contract encodes final target and rejects ambiguous responses`() {
        val index = AtomicInteger()
        val queries = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.createContext("/") {
            queries += it.requestURI.rawQuery
            it.reply(listOf(" true \n", "false", "{\"allowed\":true}")[index.getAndIncrement()], contentType = "text/plain")
        }
        val client = LegacyWhitelistClient(URI("http://127.0.0.1:${server.address.port}/check"), transport())
        val uuid = UUID.randomUUID()
        assertInstanceOf(AdmissionResult.Allowed::class.java, client.check(uuid, "survival & test").get(3, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Denied("ACCESS_DENIED"), client.check(uuid, "b").get(3, TimeUnit.SECONDS))
        assertEquals(AdmissionResult.Unavailable("INVALID_RESPONSE"), client.check(uuid, "b").get(3, TimeUnit.SECONDS))
        assertEquals("uuid=$uuid&originalServer=survival+%26+test", queries.first())
    }
}
