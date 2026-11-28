package com.LZAlien.lASVCPlugin.provider.stock

import com.LZAlien.lASVCPlugin.gateway.login.*
import com.LZAlien.lASVCPlugin.gateway.runtime.*
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.*
import com.velocitypowered.api.event.player.*
import com.velocitypowered.api.proxy.InboundConnection
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.util.GameProfile
import net.elytrium.limboapi.api.Limbo
import net.elytrium.limboapi.api.LimboFactory
import net.elytrium.limboapi.api.LimboSessionHandler
import net.elytrium.limboapi.api.chunk.Dimension
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent
import net.elytrium.limboapi.api.player.GameMode
import net.elytrium.limboapi.api.player.LimboPlayer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.IdentityHashMap
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.*
import java.util.function.BiConsumer

/** Public Velocity and LimboAPI only. Requires a direct ingress and trusted co-installed plugins. */
class StockVelocityProvider : GatewayNativeProvider {
    override val id = "velocity-stock-4.1.0"

    override fun prepare(proxy: ProxyServer, settings: GatewaySettings,
                         observations: BiConsumer<String, Map<String, Any>>): GatewayPlatform {
        pin(proxy, "bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d")
        val factory = proxy.pluginManager.getPlugin("limboapi").orElseThrow().instance.orElseThrow() as LimboFactory
        pin(factory, "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18")
        return StockPlatform(proxy, settings, factory, observations)
    }

    private fun pin(instance: Any, expected: String) {
        val path = Path.of(instance.javaClass.protectionDomain.codeSource.location.toURI())
        require(Files.isRegularFile(path)) { "Stock gateway requires the pinned distribution JARs" }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(Files.newInputStream(path), digest).use { stream ->
            stream.transferTo(java.io.OutputStream.nullOutputStream())
        }
        require(HexFormat.of().formatHex(digest.digest()) == expected) { "Stock gateway distribution digest mismatch" }
    }
}

private class StockPlatform(
    private val proxy: ProxyServer,
    private val settings: GatewaySettings,
    private val factory: LimboFactory,
    private val observations: BiConsumer<String, Map<String, Any>>,
) : GatewayPlatform, LoginWaiting {
    // The stock API does not expose the connection's event loop. Serialize our own state;
    // proxy effects use its public methods and preconnect never resumes before this check.
    @Volatile private var ownerThread: Thread? = null
    private val serial = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "laslog-stock-gateway").apply { isDaemon = true; ownerThread = this }
    }.apply { removeOnCancelPolicy = true }
    private val inbound = IdentityHashMap<InboundConnection, Channel>()
    private val profiles = IdentityHashMap<GameProfile, Channel>()
    private val players = IdentityHashMap<Player, Channel>()
    private val ends = mutableSetOf<CompletableFuture<Unit>>()
    private lateinit var core: LoginCoordinator
    private lateinit var lifecycle: NativeConnectionLifecycle
    private lateinit var confirmations: ConfirmationPoller
    private lateinit var plugin: Any
    private lateinit var limbo: Limbo
    override val waiting: LoginWaiting get() = this
    override val environment = WaitingEnvironment(WaitingKind.LIMBO)

    private class FirstRoute(val event: PlayerChooseInitialServerEvent) {
        val completed = CompletableFuture<Unit>()
        val entered = CompletableFuture<Unit>()
        var limboPlayer: LimboPlayer? = null
        var releasing = false
    }

    private class Transfer(val target: RegisteredServer, val previous: ServerConnection?, val previousServer: RegisteredServer?) {
        val settled = CompletableFuture<Boolean>()
        var connected = false
    }

    private inner class Channel(val connection: InboundConnection) : LoginChannel {
        override val nativeHandle: UUID = UUID.randomUUID()
        override val owner: Executor get() = serial
        val endOperation: UUID = UUID.randomUUID()
        val closed = CompletableFuture<Unit>()
        var original: NativeIdentity? = null
        var profile: GameProfile? = null
        var player: Player? = null
        var claimed = false
        var removed = false
        var first: FirstRoute? = null
        var initialTarget: RegisteredServer? = null
        var transfer: Transfer? = null
        var expiry: ScheduledFuture<*>? = null
        override fun claimLogin(): Boolean {
            if (claimed || removed || !isOwnerThread()) return false
            claimed = true
            return true
        }
        override fun isOwnerThread() = Thread.currentThread() === ownerThread
        override fun isActive() = !removed && (player?.isActive ?: connection.isActive)
        override fun isRegistered(): Boolean = player?.let { proxy.getPlayer(it.uniqueId).orElse(null) === it } == true
        override fun currentBackend(): String? = player?.currentServer?.orElse(null)?.serverInfo?.name
        override fun disconnect(reason: String) {
            player?.disconnect(unavailable)
        }
        override fun physicalClosed(): CompletionStage<Unit> = closed
    }

    override fun register(owner: Any, core: LoginCoordinator, lifecycle: NativeConnectionLifecycle,
                          services: Executor, confirmations: ConfirmationPoller) {
        this.plugin = owner
        this.core = core
        this.lifecycle = lifecycle
        this.confirmations = confirmations
        limbo = factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END, 0.0, 64.0, 0.0, 0f, 0f))
            .setName("LASLOG confirmation").setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2)
            .setReadTimeout(Math.toIntExact(settings.login.maximumWaiting.toMillis()))
        val command = SimpleCommand { invocation ->
            val player = invocation.source() as? Player ?: return@SimpleCommand
            val arguments = invocation.arguments()
            if (arguments.size == 2 && arguments[0] == "link") post {
                val channel = players[player] ?: return@post
                when (arguments[1]) {
                    "retry" -> core.retryChallengeDelivery(channel)
                    "replace" -> core.replaceChallenge(channel)
                }
            }
        }
        limbo.registerCommand(proxy.commandManager.metaBuilder("laslog").plugin(owner).build(), command)
        proxy.eventManager.register(owner, this)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun route(event: PreLoginEvent): EventTask = event({ event.result = PreLoginEvent.PreLoginComponentResult.denied(unavailable) }) {
        val connection = event.connection
        if (!event.result.isAllowed) return@event unit()
        val protocol = connection.protocolVersion.protocol
        val hint = event.uniqueId
        if (inbound.size + players.size >= settings.login.maximumConnections) {
            inbound.values.filterNot { it.isActive() }.forEach { forget(it, physical = false) }
        }
        if (!connection.isActive || inbound.size + players.size >= settings.login.maximumConnections || connection in inbound ||
            (protocol < 760 && hint != null) || (protocol >= 764 && hint == null) || !healthy()) {
            throw LoginFailure("UNSUPPORTED_OR_UNAVAILABLE_LOGIN")
        }
        val channel = Channel(connection)
        inbound[connection] = channel
        val hello = LoginHello(event.username, protocol, protocol, if (hint == null) UuidSource.ABSENT else UuidSource.CLIENT, hint)
        core.begin(channel, hello).thenApplyAsync({ decision ->
            if (!channel.isActive() || !event.result.isAllowed) throw LoginFailure("LOGIN_ENDED")
            // A pre-Player failure may have no disconnect event. At attempt expiry drop the
            // local correlation, not an invented authentication result or physical receipt.
            val remaining = Duration.between(Instant.now(), decision.expiresAt).toMillis()
            if (remaining <= 0) throw LoginFailure("ATTEMPT_EXPIRED")
            channel.expiry = serial.schedule({
                if (!channel.isRegistered()) forget(channel, physical = false)
            }, remaining, TimeUnit.MILLISECONDS)
            event.result = when (decision.mode) {
                AuthenticationMode.PREMIUM -> PreLoginEvent.PreLoginComponentResult.forceOnlineMode()
                AuthenticationMode.OFFLINE -> PreLoginEvent.PreLoginComponentResult.forceOfflineMode()
            }
            observe("STOCK_LOGIN_ROUTED", channel, "mode" to decision.mode.name)
        }, serial).whenCompleteAsync({ _, failure -> if (failure != null) forget(channel, physical = false) }, serial)
    }

    /** LimboAPI must invoke this with the original InboundConnection before creating its Player. */
    @Subscribe(priority = Short.MAX_VALUE)
    fun profile(event: GameProfileRequestEvent): EventTask = event({}) {
        val channel = inbound[event.connection] ?: return@event unit()
        val original = event.originalProfile
        val effective = event.gameProfile
        if (!channel.isActive() || channel.original != null || profiles.containsKey(effective) ||
            original.id != effective.id || original.name != effective.name) {
            forget(channel, physical = false)
            return@event unit()
        }
        val identity = NativeIdentity(channel.nativeHandle, 1, mode(event.isOnlineMode), original.id, original.name)
        core.recordNativeIdentity(channel, identity).thenApplyAsync({
            channel.original = identity
            channel.profile = effective
            profiles[effective] = channel
        }, serial).whenCompleteAsync({ _, failure -> if (failure != null) forget(channel, physical = false) }, serial)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun associate(event: LoginLimboRegisterEvent): EventTask = event({ event.player.disconnect(unavailable) }) {
        val player = event.player
        val channel = profiles.remove(player.gameProfile) ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!player.isActive || !matches(channel, player) || players.containsKey(player)) {
            forget(channel, physical = false)
            throw LoginFailure("IDENTITY_EVIDENCE_MISMATCH")
        }
        inbound.remove(channel.connection)
        channel.profile = null
        channel.player = player
        players[player] = channel
        unit()
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun register(event: LoginEvent): EventTask = event({ event.result = com.velocitypowered.api.event.ResultedEvent.ComponentResult.denied(unavailable) }) {
        val player = event.player
        val channel = players[player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!event.result.isAllowed || !player.isActive || !healthy() || !matches(channel, player)) {
            forget(channel, physical = false)
            throw LoginFailure("LOGIN_NOT_AVAILABLE")
        }
        core.finishIdentity(channel, EffectiveIdentity(player.uniqueId, player.username, mode(player.isOnlineMode))).thenApplyAsync({
            observe("STOCK_LOGIN_ACCEPTED", channel, "phase" to it.phase.name)
        }, serial)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun chooseInitial(event: PlayerChooseInitialServerEvent): EventTask = event({ event.player.disconnect(unavailable) }) {
        val channel = players[event.player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!channel.isRegistered() || !matches(channel, event.player)) throw LoginFailure("LOGIN_NOT_REGISTERED")
        channel.expiry?.cancel(false)
        core.snapshot(channel).thenComposeAsync({ view ->
            when (view.phase) {
                LoginPhase.IDENTITY_CONFIRMED -> {
                    channel.initialTarget = event.initialServer.orElse(null)
                    unit()
                }
                LoginPhase.WAITING_CONFIRMATION -> {
                    if (channel.first != null || event.initialServer.isEmpty) throw LoginFailure("INITIAL_SERVER_UNAVAILABLE")
                    val first = FirstRoute(event)
                    channel.first = first
                    core.presentWaiting(channel).whenCompleteAsync({ _, failure ->
                        if (failure != null) first.completed.completeExceptionally(failure)
                    }, serial)
                    first.completed.orTimeout(settings.login.maximumWaiting.plus(settings.login.transferTimeout).toMillis(), TimeUnit.MILLISECONDS)
                }
                else -> throw LoginFailure("LOGIN_NOT_AVAILABLE")
            }
        }, serial)
    }

    override fun enter(channel: LoginChannel): CompletionStage<Unit> {
        channel as Channel
        val player = channel.player ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        val first = channel.first ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        limbo.spawnPlayer(player, object : LimboSessionHandler {
            override fun onSpawn(server: Limbo, joined: LimboPlayer) = post {
                if (!channel.isActive() || !channel.isRegistered() || joined.proxyPlayer !== player || channel.first !== first) {
                    first.entered.completeExceptionally(LoginFailure("WAITING_OWNER_UNAVAILABLE"))
                } else {
                    first.limboPlayer = joined
                    joined.disableFalling()
                    if (confirmations.track(channel)) first.entered.complete(Unit)
                    else first.entered.completeExceptionally(LoginFailure("CONFIRMATION_CAPACITY"))
                }
            }
        })
        return first.entered
    }

    override fun present(channel: LoginChannel, link: ConfirmationLink): CompletionStage<Unit> {
        channel as Channel
        val player = channel.player ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        val message = settings.confirmationMessage
        if (!channel.isActive() || channel.first?.limboPlayer == null) throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        player.sendMessage(Component.text(message.prefix)
            .append(Component.text(message.label).clickEvent(ClickEvent.openUrl(link.uri.toASCIIString())))
            .append(Component.text(message.suffix)))
        return unit()
    }

    override fun confirmed(channel: LoginChannel) {
        channel as Channel
        val first = channel.first ?: return
        val target = first.event.initialServer.orElse(null)
        val limboPlayer = first.limboPlayer
        if (!channel.isActive() || target == null || limboPlayer == null || first.releasing || !sameTarget(target)) {
            channel.disconnect("INITIAL_SERVER_UNAVAILABLE")
            return
        }
        // Target-directed exit restores the LimboAPI pipeline and fires a normal ServerPreConnectEvent.
        first.releasing = true
        channel.initialTarget = target
        limboPlayer.disconnect(target)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun transfer(event: ServerPreConnectEvent): EventTask = event({ deny(event) }) {
        val channel = players[event.player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        val target = event.result.server.orElse(null)
        val initial = channel.initialTarget
        channel.initialTarget = null
        if (!channel.isRegistered() || !channel.isActive() || !matches(channel, event.player) || channel.first?.releasing == false ||
            target == null || !sameTarget(target)) {
            if (channel.transfer == null) core.invalidate(channel)
            deny(event)
            return@event unit()
        }
        if (channel.transfer != null) {
            // Stock cannot cancel a connection request once its event has been released.
            deny(event)
            return@event unit()
        }
        val previous = event.player.currentServer.orElse(null)
        val decided = CompletableFuture<Unit>()
        val canFallback = previous == null && event.previousServer == null &&
            target === initial && event.originalServer === target
        val deadline = if (canFallback) System.nanoTime() + settings.login.transferTimeout.toNanos() else 0L
        var alternatives: ListIterator<String>? = null
        var tried: MutableSet<String>? = null

        fun nextAlternative(): RegisteredServer? {
            val candidates = alternatives ?: initialAlternatives(event.player, target).also { alternatives = it }
            val visited = tried ?: hashSetOf(target.serverInfo.name.lowercase(Locale.ROOT)).also { tried = it }
            while (candidates.hasNext()) {
                val name = candidates.next()
                if (visited.add(name.lowercase(Locale.ROOT))) {
                    proxy.getServer(name).orElse(null)?.let { return it }
                }
            }
            return null
        }

        fun currentAttempt() = !decided.isDone && channel.transfer == null && channel.isActive() &&
            channel.isRegistered() && matches(channel, event.player) && event.result.server.orElse(null) === target &&
            sameTarget(target) && event.player.currentServer.orElse(null) === previous

        fun attempt(candidate: RegisteredServer) {
            core.admitTarget(channel, candidate.serverInfo.name) { permit ->
                if (!currentAttempt() ||
                    (candidate !== target && (!sameTarget(candidate) || System.nanoTime() - deadline >= 0)) ||
                    !permit.claim(candidate.serverInfo.name)) {
                    CompletableFuture.completedFuture(false)
                } else {
                    val transfer = Transfer(candidate, previous, event.previousServer)
                    channel.transfer = transfer
                    transfer.settled.whenCompleteAsync({ _, _ ->
                        if (channel.transfer === transfer) channel.transfer = null
                    }, serial)
                    // Velocity uses the final event result directly; it does not re-fire preconnect for this replacement.
                    if (candidate !== target) event.result = ServerPreConnectEvent.ServerResult.allowed(candidate)
                    decided.complete(Unit)
                    transfer.settled
                }
            }.whenCompleteAsync({ result, failure ->
                observe("STOCK_TARGET_RESULT", channel, "target" to candidate.serverInfo.name,
                    "disposition" to (if (failure == null) result.disposition else "UNCONFIRMED"))
                if (decided.isDone) return@whenCompleteAsync
                if (canFallback && failure == null && result.disposition == "DENIED" && result.reasonCode == "SERVER_BANNED" &&
                    currentAttempt() && System.nanoTime() - deadline < 0) {
                    val next = nextAlternative()
                    if (next != null) {
                        attempt(next)
                        return@whenCompleteAsync
                    }
                }
                deny(event)
                if (channel.currentBackend() == null) channel.disconnect("INITIAL_ADMISSION_DENIED")
                else if (channel.isActive()) channel.player?.sendMessage(unavailable)
                decided.complete(Unit)
            }, serial).exceptionally { failure ->
                decided.completeExceptionally(failure)
                null
            }
        }

        attempt(target)
        decided
    }

    private fun initialAlternatives(player: Player, initial: RegisteredServer): ListIterator<String> {
        val config = proxy.configuration
        val host = player.virtualHost.orElse(null)?.hostString?.lowercase(Locale.ROOT)
        val order = host?.let { config.forcedHosts[it] }?.takeIf { it.isNotEmpty() } ?: config.attemptConnectionOrder
        val position = order.indexOfFirst { it.equals(initial.serverInfo.name, ignoreCase = true) }
        return order.listIterator(if (position < 0) order.size else position + 1)
    }

    // On the pinned proxy this event identifies the target before the client transition finishes.
    @Subscribe(priority = Short.MIN_VALUE)
    fun connected(event: ServerConnectedEvent): EventTask = event({ event.player.disconnect(unavailable) }) {
        val player = event.player
        if (!player.isActive) return@event unit()
        val channel = players[player]
        val target = event.server
        val transfer = approvedArrival(player, channel, target, event.previousServer.orElse(null))
        if (transfer == null || transfer.connected) rejectArrival(player, channel, target)
        else transfer.connected = true
        unit()
    }

    @Subscribe
    fun arrived(event: ServerPostConnectEvent) {
        val player = event.player
        val actual = player.currentServer.orElse(null) ?: return
        val previous = event.previousServer
        post {
            if (!player.isActive || player.currentServer.orElse(null) !== actual) return@post
            val channel = players[player]
            val target = actual.server
            val transfer = approvedArrival(player, channel, target, previous)
            if (channel == null || transfer == null || !transfer.connected || actual === transfer.previous) {
                rejectArrival(player, channel, target)
                return@post
            }
            transfer.settled.complete(true)
            channel.first?.let { first ->
                // The held stock first-route event can now finish with the already-connected target.
                // Stock returns ALREADY_CONNECTED without opening another backend socket.
                first.event.setInitialServer(target)
                channel.first = null
                first.completed.complete(Unit)
            }
        }
    }

    private fun approvedArrival(player: Player, channel: Channel?, target: RegisteredServer, previous: RegisteredServer?): Transfer? {
        val transfer = channel?.transfer ?: return null
        return transfer.takeIf {
            channel.isRegistered() && matches(channel, player) && !it.settled.isDone &&
                it.target === target && it.previousServer === previous && sameTarget(target)
        }
    }

    private fun rejectArrival(player: Player, channel: Channel?, target: RegisteredServer) {
        player.disconnect(unavailable)
        val reason = "UNVERIFIED_BACKEND_ARRIVAL"
        val name = target.serverInfo.name
        if (channel == null) observations.accept("STOCK_BACKEND_ARRIVAL_REJECTED", mapOf("target" to name, "reason" to reason))
        else observe("STOCK_BACKEND_ARRIVAL_REJECTED", channel, "target" to name, "reason" to reason)
    }

    @Subscribe(priority = Short.MAX_VALUE)
    fun kicked(event: KickedFromServerEvent): EventTask = event({}) {
        val channel = players[event.player] ?: return@event unit()
        val transfer = channel.transfer ?: return@event unit()
        if (event.server === transfer.target && event.player.currentServer.orElse(null) === transfer.previous) {
            transfer.settled.complete(false)
            channel.transfer = null
        }
        unit()
    }

    @Subscribe
    fun disconnected(event: DisconnectEvent) = post {
        val channel = players[event.player] ?: return@post
        if (!event.player.isActive) forget(channel, physical = true)
    }

    private fun forget(channel: Channel, physical: Boolean) {
        if (channel.removed) return
        channel.removed = true
        channel.expiry?.cancel(false)
        inbound.remove(channel.connection, channel)
        channel.profile?.let { profiles.remove(it, channel) }
        channel.player?.let { players.remove(it, channel) }
        confirmations.untrack(channel)
        channel.first?.let { first ->
            first.entered.completeExceptionally(LoginFailure("CONNECTION_ENDED"))
            first.completed.completeExceptionally(LoginFailure("CONNECTION_ENDED"))
        }
        channel.transfer?.settled?.complete(false)
        if (physical) {
            val written = lifecycle.endNativeConnection(NativeConnectionEnd(channel.endOperation, channel.nativeHandle, "NATIVE_CHANNEL_CLOSED"))
                .toCompletableFuture()
            ends.add(written)
            written.whenCompleteAsync({ _, failure ->
                ends.remove(written)
                if (failure == null) channel.closed.complete(Unit) else channel.closed.completeExceptionally(failure)
            }, serial)
        }
        core.close(channel, if (physical) "NATIVE_CHANNEL_CLOSED" else "LOGIN_OBSERVATION_ENDED")
    }

    override fun drainNativeEnds(): CompletionStage<Void> {
        val done = CompletableFuture<Void>()
        post {
            CompletableFuture.allOf(*ends.toTypedArray()).whenComplete { _, failure ->
                if (failure == null) done.complete(null) else done.completeExceptionally(failure)
            }
        }
        return done.orTimeout(settings.closures.requestTimeout.toMillis(), TimeUnit.MILLISECONDS)
    }

    override fun close() {
        if (::plugin.isInitialized) proxy.eventManager.unregisterListener(plugin, this)
        if (::limbo.isInitialized) limbo.dispose()
        serial.shutdownNow()
    }

    private fun event(reject: () -> Unit, action: () -> CompletionStage<Unit>): EventTask {
        val completed = CompletableFuture<Unit>()
        try {
            serial.execute {
                try {
                    action().whenComplete { _, failure ->
                        if (failure != null) reject()
                        completed.complete(Unit)
                    }
                } catch (_: Exception) {
                    reject()
                    completed.complete(Unit)
                }
            }
        } catch (_: RejectedExecutionException) {
            reject()
            completed.complete(Unit)
        }
        return EventTask.resumeWhenComplete(completed)
    }

    private fun post(action: () -> Unit) {
        try { serial.execute(action) } catch (_: RejectedExecutionException) { /* shutting down */ }
    }
    private fun matches(channel: Channel, player: Player) = channel.original?.let {
        it.uuid == player.uniqueId && it.exactName == player.username && it.mode == mode(player.isOnlineMode)
    } == true
    private fun healthy() = (lifecycle as? NativeClosureHealth)?.acceptingNativeWork() != false
    private fun sameTarget(target: RegisteredServer) = proxy.getServer(target.serverInfo.name).orElse(null) === target
    private fun mode(online: Boolean) = if (online) AuthenticationMode.PREMIUM else AuthenticationMode.OFFLINE
    private fun deny(event: ServerPreConnectEvent) { event.result = ServerPreConnectEvent.ServerResult.denied() }
    private fun observe(kind: String, channel: Channel, vararg fields: Pair<String, Any>) =
        observations.accept(kind, mapOf("handle" to channel.nativeHandle.toString(), *fields))
    private fun unit() = CompletableFuture.completedFuture(Unit)

    private val unavailable = Component.text("LASLOG 无法确认这次登录或入服。请检查当前连接与服务器权限。")
}
