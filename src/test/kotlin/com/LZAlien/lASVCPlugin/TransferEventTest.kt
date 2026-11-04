package com.LZAlien.lASVCPlugin

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.LZAlien.lASVCPlugin.gateway.LegacyWhitelistClient
import com.LZAlien.lASVCPlugin.gateway.LegacyTransferListener
import com.sun.net.httpserver.HttpServer
import com.velocitypowered.api.event.Continuation
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TransferEventTest {
    private lateinit var server: HttpServer
    private lateinit var transport: GatewayHttpTransport
    private lateinit var plugin: LegacyTransferListener
    private val executor = Executors.newCachedThreadPool()
    private val disconnects = AtomicInteger()
    private val messages = AtomicInteger()

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        transport = GatewayHttpTransport(Duration.ofSeconds(2))
        plugin = LegacyTransferListener(LoggerFactory.getLogger("test"), LegacyWhitelistClient(
            URI("http://127.0.0.1:${server.address.port}/check"), transport,
        ), transport)
    }

    @AfterEach
    fun stop() {
        transport.shutdown()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun player(): Player {
        val uuid = UUID.randomUUID()
        return proxy(Player::class.java) { name ->
            when (name) {
                "getUniqueId" -> uuid
                "getCurrentServer" -> java.util.Optional.empty<com.velocitypowered.api.proxy.ServerConnection>()
                "isActive" -> true
                "sendMessage" -> { messages.incrementAndGet(); null }
                "disconnect" -> { disconnects.incrementAndGet(); null }
                else -> null
            }
        }
    }

    private fun backend(name: String): RegisteredServer {
        val info = ServerInfo(name, InetSocketAddress("127.0.0.1", 25565))
        return proxy(RegisteredServer::class.java) { if (it == "getServerInfo") info else null }
    }

    private fun <T> proxy(type: Class<T>, call: (String) -> Any?): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { instance, method, args ->
            when (method.name) {
                "equals" -> instance === args?.get(0)
                "hashCode" -> System.identityHashCode(instance)
                "toString" -> "Test${type.simpleName}"
                else -> call(method.name)
            }
        },
    )

    private fun execute(task: EventTask?): CompletableFuture<Unit> {
        val completed = CompletableFuture<Unit>()
        if (task == null) completed.complete(Unit)
        else task.execute(object : Continuation {
            override fun resume() { completed.complete(Unit) }
            override fun resumeWithException(exception: Throwable) { completed.completeExceptionally(exception) }
        })
        return completed
    }

    @Test
    fun `checks redirected selected target and preserves current server on denial`() {
        val query = CompletableFuture<String>()
        server.createContext("/") {
            query.complete(it.requestURI.rawQuery)
            it.sendResponseHeaders(200, 5)
            it.responseBody.use { body -> body.write("false".toByteArray()) }
        }
        val requested = backend("requested")
        val redirected = backend("redirected")
        val event = ServerPreConnectEvent(player(), requested, backend("current"))
        event.result = ServerPreConnectEvent.ServerResult.allowed(redirected)
        execute(plugin.onPlayerConnection(event)).get(3, TimeUnit.SECONDS)
        assertTrue(query.get().contains("originalServer=redirected"))
        assertFalse(event.result.isAllowed)
        assertEquals(0, disconnects.get())
        assertEquals(1, messages.get())
    }

    @Test
    fun `initial denial keeps the existing website guidance`() {
        server.createContext("/") {
            it.sendResponseHeaders(200, 5)
            it.responseBody.use { body -> body.write("false".toByteArray()) }
        }
        val event = ServerPreConnectEvent(player(), backend("target"))
        execute(plugin.onPlayerConnection(event)).get(3, TimeUnit.SECONDS)
        assertFalse(event.result.isAllowed)
        assertEquals(1, disconnects.get())
    }

    @Test
    fun `existing event denial cannot be overwritten by a whitelist request`() {
        val calls = AtomicInteger()
        server.createContext("/") { calls.incrementAndGet(); it.close() }
        val event = ServerPreConnectEvent(player(), backend("target"))
        event.result = ServerPreConnectEvent.ServerResult.denied()
        assertNull(plugin.onPlayerConnection(event))
        assertFalse(event.result.isAllowed)
        assertEquals(0, calls.get())
    }

    @Test
    fun `disconnect prevents late allow and HTTP wait does not block event listener`() {
        val received = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.createContext("/") {
            received.countDown()
            release.await(2, TimeUnit.SECONDS)
            try {
                it.sendResponseHeaders(200, 4)
                it.responseBody.use { body -> body.write("true".toByteArray()) }
            } finally { it.close() }
        }
        val player = player()
        val event = ServerPreConnectEvent(player, backend("target"), backend("current"))
        val pending = execute(plugin.onPlayerConnection(event))
        assertTrue(received.await(1, TimeUnit.SECONDS))
        assertFalse(pending.isDone)
        plugin.onDisconnect(DisconnectEvent(player, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN))
        release.countDown()
        pending.get(3, TimeUnit.SECONDS)
        assertFalse(event.result.isAllowed)
        assertEquals(0, disconnects.get())
    }

    @Test
    fun `newer transfer wins when an earlier allow returns late`() {
        val firstReceived = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        server.createContext("/") { exchange ->
            if (exchange.requestURI.rawQuery.contains("originalServer=first")) {
                firstReceived.countDown()
                releaseFirst.await(2, TimeUnit.SECONDS)
            }
            exchange.sendResponseHeaders(200, 4)
            exchange.responseBody.use { it.write("true".toByteArray()) }
        }
        val player = player()
        val current = backend("current")
        val first = ServerPreConnectEvent(player, backend("first"), current)
        val firstCompleted = execute(plugin.onPlayerConnection(first))
        assertTrue(firstReceived.await(1, TimeUnit.SECONDS))
        val second = ServerPreConnectEvent(player, backend("second"), current)
        execute(plugin.onPlayerConnection(second)).get(3, TimeUnit.SECONDS)
        assertEquals("second", second.result.server.orElseThrow().serverInfo.name)
        releaseFirst.countDown()
        firstCompleted.get(3, TimeUnit.SECONDS)
        assertFalse(first.result.isAllowed)
        assertEquals(0, disconnects.get())
        assertEquals(0, messages.get())
    }

    @Test
    fun `new request already denied upstream still invalidates an earlier pending allow`() {
        val received = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.createContext("/") {
            received.countDown()
            release.await(2, TimeUnit.SECONDS)
            it.sendResponseHeaders(200, 4)
            it.responseBody.use { body -> body.write("true".toByteArray()) }
        }
        val player = player()
        val current = backend("current")
        val first = ServerPreConnectEvent(player, backend("first"), current)
        val pending = execute(plugin.onPlayerConnection(first))
        assertTrue(received.await(1, TimeUnit.SECONDS))
        val next = ServerPreConnectEvent(player, backend("next"), current)
        next.result = ServerPreConnectEvent.ServerResult.denied()
        assertNull(plugin.onPlayerConnection(next))
        release.countDown()
        pending.get(3, TimeUnit.SECONDS)
        assertFalse(first.result.isAllowed)
        assertFalse(next.result.isAllowed)
    }

    @Test
    fun `service outage blocks B without dropping current A`() {
        server.createContext("/") {
            it.sendResponseHeaders(503, -1)
            it.close()
        }
        val event = ServerPreConnectEvent(player(), backend("b"), backend("a"))
        execute(plugin.onPlayerConnection(event)).get(3, TimeUnit.SECONDS)
        assertFalse(event.result.isAllowed)
        assertEquals(0, disconnects.get())
        assertEquals(1, messages.get())
    }
}
