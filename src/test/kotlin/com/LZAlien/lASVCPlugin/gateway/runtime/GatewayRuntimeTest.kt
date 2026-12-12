package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.login.*
import com.LZAlien.lASVCPlugin.LASVCPlugin
import com.sun.net.httpserver.HttpServer
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.event.connection.PreLoginEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.proxy.InboundConnection
import com.velocitypowered.api.proxy.Player
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import org.slf4j.LoggerFactory

class GatewayRuntimeTest {
    @TempDir lateinit var directory: Path
    private val gateway = UUID.randomUUID()
    private val credential = "$gateway.${"a".repeat(43)}"
    private fun configuration(base: String = "https://laslog.example/api/v1/gateway/") = """
        format=1
        login-ingress=direct
        backend-uri=$base
        confirmation-origin=https://laslog.example
        allow-loopback-http=true
        credential-environment=TEST_GATEWAY_SECRET
        http-timeout=PT0.1S
        service-timeout=PT1S
        transfer-timeout=PT10S
        maximum-waiting=PT30S
        maximum-connections=8
        service-threads=2
        service-queue=16
        confirmation-interval=PT0.1S
        endpoint-interval=PT2S
        execution-wait=PT0.01S
        execution-interval=PT0.1S
        execution-timeout=PT1S
        execution-batch=8
        journal-directory=journal
        journal-maximum-records=8
        journal-maximum-bytes=65536
        journal-retention=PT12H
        journal-interval=PT0.1S
        journal-request-timeout=PT0.1S
        journal-batch=8
    """.trimIndent()

    private fun proxy(): ProxyServer {
        val target = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RegisteredServer::class.java)) { _, method, _ -> if (method.name == "getServerInfo") com.velocitypowered.api.proxy.server.ServerInfo("game", InetSocketAddress("127.0.0.1", 25566)) else null } as RegisteredServer
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ProxyServer::class.java)) { _, method, args ->
            when (method.name) { "getServer" -> if ((args!![0] as String).equals("game", ignoreCase = true)) Optional.of(target) else Optional.empty<RegisteredServer>(); "getAllServers" -> listOf(target); else -> null }
        } as ProxyServer
    }
    private class Provider(private val fail: String? = null) : GatewayNativeProvider {
        override val id = "fixture"
        var closed = false
        var registered = false
        override fun prepare(proxy: ProxyServer, settings: GatewaySettings, waitingServer: RegisteredServer?,
                             observations: BiConsumer<String, Map<String, Any>>): GatewayPlatform {
            if (fail == "prepare") error("fixture prepare failure")
            return object : GatewayPlatform {
                override val waiting = object : LoginWaiting {
                    override fun enter(channel: LoginChannel) = CompletableFuture.completedFuture(Unit)
                    override fun present(channel: LoginChannel, link: ConfirmationLink) = CompletableFuture.completedFuture(Unit)
                }
                override fun register(owner: Any, core: LoginCoordinator, lifecycle: NativeConnectionLifecycle, services: Executor, confirmations: ConfirmationPoller) {
                    assertTrue(lifecycle is DurableNativeClosureLifecycle)
                    if (fail == "register") error("fixture register failure")
                    registered = true
                }
                override fun drainNativeEnds(): CompletionStage<Void> = CompletableFuture.completedFuture(null)
                override fun confirmed(channel: LoginChannel) { assertTrue(channel.isRegistered()) }
                override fun close() { closed = true }
            }
        }
    }
    @Test fun `configuration rejects duplicate unknown secret and authority-changing malformed inputs`() {
        val valid = configuration()
        val settings = GatewaySettings.parse(valid, directory)
        assertEquals(directory.resolve("journal"), settings.journalDirectory)
        assertNull(settings.waitingServer)
        assertEquals("Wait-Exact", GatewaySettings.parse(valid + "\nwaiting-server=Wait-Exact", directory).waitingServer)
        assertFalse(settings.toString().contains(credential))
        for (invalid in listOf(valid + "\nformat=1", valid + "\ncredential=$credential", valid + "\nunknown=x",
            valid + "\nauto-enter=true", valid + "\nprovider=velocity-stock-4.1.0",
            valid.replace("login-ingress=direct", "login-ingress=translated"),
            valid.replace("http-timeout=PT0.1S", "http-timeout=PT0S"),
            valid.replace("journal-maximum-records=8", "journal-maximum-records=7"),
            valid + "\ninitial-target=game", valid + "\nwaiting-server=", valid + "\nwaiting-server=invalid/name",
            valid + "\nwaiting-server=game ", valid + "\nwaiting-server=game\nwaiting-server=other",
            valid + "\ntarget.game=12345678-1234-4234-8234-123456789abc",
            valid.replace("backend-uri=https://laslog.example", "backend-uri=http://remote.example"),
            valid.replace("/api/v1/gateway/", "/wrong/"),
            valid.replace("execution-timeout=PT1S", "execution-timeout=PT0.01S"),
            valid.replace("confirmation-origin=https://laslog.example", "confirmation-origin=https://laslog.example/path"))) {
            assertThrows(IllegalArgumentException::class.java) { GatewaySettings.parse(invalid, directory) }
        }
    }
    @Test fun `startup failure at provider boundaries releases the journal and resources`() {
        Files.createDirectory(directory.resolve("journal"))
        val settings = GatewaySettings.parse(configuration(), directory)
        for (invalid in listOf("unknown", "GAME")) {
            val explicit = GatewaySettings.parse(configuration() + "\nwaiting-server=$invalid", directory)
            assertThrows(IllegalArgumentException::class.java) {
                GatewayRuntime.start(this, proxy(), explicit, mapOf("TEST_GATEWAY_SECRET" to credential), BiConsumer { _, _ -> }, Provider())
            }
        }
        for (failure in listOf("prepare", "register")) {
            val provider = Provider(failure)
            assertThrows(IllegalStateException::class.java) {
                GatewayRuntime.start(this, proxy(), settings, mapOf("TEST_GATEWAY_SECRET" to credential), BiConsumer { _, _ -> }, provider)
            }
            if (failure == "register") assertTrue(provider.closed)
            NativeClosureJournal(settings.journalDirectory, settings.backend, gateway, settings.closures).use { assertTrue(it.pending().isEmpty()) }
        }
    }
    @Test fun `configured startup polls real authenticated HTTP and idempotent shutdown releases ownership`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val request = CompletableFuture<String>()
        server.createContext("/api/v1/gateway/execution-commands") { exchange ->
            request.complete(exchange.requestHeaders.getFirst("Authorization"))
            val bytes = """{"requestId":"fixture","data":{"commands":[]}}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            Files.createDirectory(directory.resolve("journal"))
            val settings = GatewaySettings.parse(configuration("http://127.0.0.1:${server.address.port}/api/v1/gateway/"), directory)
            val provider = Provider()
            val runtime = GatewayRuntime.start(this, proxy(), settings, mapOf("TEST_GATEWAY_SECRET" to credential), BiConsumer { _, _ -> }, provider)
            try { assertTrue(provider.registered); assertEquals("Bearer $credential", request.get(3, TimeUnit.SECONDS)) }
            finally { runtime.shutdown().toCompletableFuture().get(3, TimeUnit.SECONDS) }
            runtime.shutdown().toCompletableFuture().get(3, TimeUnit.SECONDS)
            assertTrue(provider.closed)
            NativeClosureJournal(settings.journalDirectory, settings.backend, gateway, settings.closures).use { assertTrue(it.pending().isEmpty()) }
        } finally { server.stop(0) }
    }
    @Test fun `missing credential or unsupported gateway features refuse before provider registration`() {
        val provider = Provider()
        val settings = GatewaySettings.parse(configuration(), directory)
        assertThrows(IllegalArgumentException::class.java) {
            GatewayRuntime.start(this, proxy(), settings, emptyMap(), BiConsumer { _, _ -> }, provider)
        }
        for (unsupported in listOf("LASLOG_SCOPED_END_ENABLED" to "true", "LASLOG_SOURCE_PROVENANCE" to "DIRECT")) {
            assertThrows(IllegalArgumentException::class.java) {
                GatewayRuntime.start(this, proxy(), settings, mapOf("TEST_GATEWAY_SECRET" to credential, unsupported), BiConsumer { _, _ -> }, provider)
            }
        }
        assertFalse(provider.registered)
    }
    @Test fun `normal entry with missing configuration refuses login and transfer without legacy fallback`() {
        val server = proxy()
        val plugin = LASVCPlugin(server, LoggerFactory.getLogger("gateway-entry-test"), directory)
        plugin.initialize(ProxyInitializeEvent())
        val inbound = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InboundConnection::class.java)) { _, _, _ -> null } as InboundConnection
        val login = PreLoginEvent(inbound, "Example")
        plugin.unavailable(login)
        assertFalse(login.result.isAllowed)
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            if (method.name == "getCurrentServer") Optional.empty<com.velocitypowered.api.proxy.ServerConnection>() else null
        } as Player
        val transfer = ServerPreConnectEvent(player, server.getServer("game").orElseThrow())
        plugin.unavailable(transfer)
        assertFalse(transfer.result.isAllowed)
    }
}
