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

    override fun prepare(proxy: ProxyServer, settings: GatewaySettings, waitingServer: RegisteredServer?,
                         observations: BiConsumer<String, Map<String, Any>>): GatewayPlatform {
        pin(proxy, "bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d", GatewayStartupHint.VELOCITY_PIN)
        val limboPlugin = proxy.pluginManager.getPlugin("limboapi").orElse(null)
        val limbo = limboPlugin?.instance?.orElse(null)
        if (limbo == null && (waitingServer == null || limboPlugin != null)) {
            throw GatewayStartupFailure(GatewayStartupHint.LIMBO_MISSING)
        }
        if (limbo != null) {
            pin(limbo, "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18", GatewayStartupHint.LIMBO_PIN)
        }
        return StockPlatform(proxy, settings, waitingServer, limbo, observations)
    }

    private fun pin(instance: Any, expected: String, hint: GatewayStartupHint) {
        val valid = try {
            val path = Path.of(instance.javaClass.protectionDomain.codeSource.location.toURI())
            val digest = MessageDigest.getInstance("SHA-256")
            Files.isRegularFile(path) && DigestInputStream(Files.newInputStream(path), digest).use { stream ->
                stream.transferTo(java.io.OutputStream.nullOutputStream())
                HexFormat.of().formatHex(digest.digest()) == expected
            }
        } catch (_: Exception) { false }
        if (!valid) throw GatewayStartupFailure(hint)
    }
}

private class StockPlatform(
    private val proxy: ProxyServer,
    private val settings: GatewaySettings,
    private val external: RegisteredServer?,
    limboInstance: Any?,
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
    private val limbo = limboInstance?.let { StockLimbo(it, ::associate) }
    private var commandRegistered = false
    override val waiting: LoginWaiting get() = this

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
        var disconnecting = false
        var first: StockWaitingRoute? = null
        var initialTarget: RegisteredServer? = null
        var transfer: Transfer? = null
        var expiry: ScheduledFuture<*>? = null
        override fun claimLogin(): Boolean {
            if (claimed || removed || !isOwnerThread()) return false
            claimed = true
            return true
        }
        override fun isOwnerThread() = Thread.currentThread() === ownerThread
        override fun isActive() = !removed && !disconnecting && (player?.isActive ?: connection.isActive)
        override fun isRegistered(): Boolean = player?.let { proxy.getPlayer(it.uniqueId).orElse(null) === it } == true
        override fun currentBackend(): String? = player?.currentServer?.orElse(null)?.server?.takeUnless(::reserved)?.serverInfo?.name
        override fun disconnect(reason: String) {
            if (disconnecting) return
            disconnecting = true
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
        val commands = proxy.commandManager
        if (commands.hasCommand("laslog")) throw GatewayStartupFailure(GatewayStartupHint.COMMAND_CONFLICT)
        val meta = commands.metaBuilder("laslog").plugin(owner).build()
        if (limbo != null) {
            if (external == null) limbo.configure(Math.toIntExact(settings.login.maximumWaiting.toMillis()), meta, command)
            proxy.eventManager.register(owner, limbo)
        }
        if (external != null) {
            commands.register(meta, command)
            commandRegistered = true
        }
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

    /** Capture the original InboundConnection before Velocity (or the pinned LimboAPI) creates its Player. */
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

    private fun associate(player: Player): EventTask = event({ player.disconnect(unavailable) }) {
        bindPlayer(player)
        unit()
    }

    private fun bindPlayer(player: Player): Channel {
        val channel = profiles.remove(player.gameProfile) ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!player.isActive || !matches(channel, player) || players.containsKey(player)) {
            forget(channel, physical = false)
            throw LoginFailure("IDENTITY_EVIDENCE_MISMATCH")
        }
        inbound.remove(channel.connection)
        channel.profile = null
        channel.player = player
        players[player] = channel
        return channel
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun register(event: LoginEvent): EventTask = event({ event.result = com.velocitypowered.api.event.ResultedEvent.ComponentResult.denied(unavailable) }) {
        val player = event.player
        val channel = if (limbo == null) bindPlayer(player) else players[player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!event.result.isAllowed || !player.isActive || !healthy() || !matches(channel, player)) {
            forget(channel, physical = false)
            throw LoginFailure("LOGIN_NOT_AVAILABLE")
        }
        core.finishIdentity(channel, EffectiveIdentity(player.uniqueId, player.username, mode(player.isOnlineMode))).thenApplyAsync({
            observe("STOCK_LOGIN_ACCEPTED", channel, "phase" to it.phase.name)
        }, serial)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun chooseInitial(event: PlayerChooseInitialServerEvent): EventTask = event({
        event.setInitialServer(null)
        event.player.disconnect(unavailable)
    }) {
        val channel = players[event.player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        if (!channel.isRegistered() || !matches(channel, event.player)) throw LoginFailure("LOGIN_NOT_REGISTERED")
        channel.expiry?.cancel(false)
        core.snapshot(channel).thenComposeAsync({ view ->
            when (view.phase) {
                LoginPhase.IDENTITY_CONFIRMED -> {
                    val target = event.initialServer.orElse(null)
                    if (target == null || reserved(target)) throw LoginFailure("INITIAL_SERVER_UNAVAILABLE")
                    channel.initialTarget = target
                    unit()
                }
                LoginPhase.WAITING_CONFIRMATION -> {
                    if (channel.first != null) throw LoginFailure("INITIAL_SERVER_UNAVAILABLE")
                    val first = if (external != null) {
                        if (!sameTarget(external)) throw LoginFailure("WAITING_SERVER_UNAVAILABLE")
                        ExternalWaitingRoute(event, external)
                    } else {
                        if (event.initialServer.isEmpty) throw LoginFailure("INITIAL_SERVER_UNAVAILABLE")
                        checkNotNull(limbo).route(event)
                    }
                    channel.first = first
                    core.presentWaiting(channel).whenCompleteAsync({ _, failure ->
                        if (failure != null) first.selected.completeExceptionally(failure)
                    }, serial)
                    first.selected.orTimeout(settings.login.maximumWaiting.plus(settings.login.transferTimeout).toMillis(), TimeUnit.MILLISECONDS)
                }
                else -> throw LoginFailure("LOGIN_NOT_AVAILABLE")
            }
        }, serial)
    }

    override fun enter(channel: LoginChannel): CompletionStage<Unit> {
        channel as Channel
        val player = channel.player ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        val first = channel.first ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        when (first) {
            is LimboWaitingRoute -> first.spawn(player, ::post) { waitingArrived(channel, first) }
            is ExternalWaitingRoute -> {
                if (!sameTarget(first.target)) throw LoginFailure("WAITING_SERVER_UNAVAILABLE")
                first.entered.orTimeout(settings.login.transferTimeout.toMillis(), TimeUnit.MILLISECONDS)
                first.select()
            }
        }
        return first.entered
    }

    private fun waitingArrived(channel: Channel, route: StockWaitingRoute) {
        val player = checkNotNull(channel.player)
        when {
            !usable(channel, player) || channel.first !== route || !route.isHere(player) ->
                route.entered.completeExceptionally(LoginFailure("WAITING_OWNER_UNAVAILABLE"))
            !confirmations.track(channel) -> route.entered.completeExceptionally(LoginFailure("CONFIRMATION_CAPACITY"))
            route.entered.complete(Unit) && route is ExternalWaitingRoute ->
                observe("STOCK_WAITING_BACKEND_ARRIVED", channel, "target" to route.target.serverInfo.name)
        }
    }

    override fun present(channel: LoginChannel, link: ConfirmationLink): CompletionStage<Unit> {
        channel as Channel
        val player = channel.player ?: throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        val message = settings.confirmationMessage
        val first = channel.first
        if (!usable(channel, player) || first?.isHere(player) != true || first is ExternalWaitingRoute && !sameTarget(first.target))
            throw LoginFailure("WAITING_OWNER_UNAVAILABLE")
        player.sendMessage(Component.text(message.prefix)
            .append(Component.text(message.label).clickEvent(ClickEvent.openUrl(link.uri.toASCIIString())))
            .append(Component.text(message.suffix)))
        return unit()
    }

    override fun confirmed(channel: LoginChannel) {
        channel as Channel
        val player = channel.player ?: return
        val first = channel.first ?: return
        if (!usable(channel, player) || !first.isHere(player)) {
            channel.disconnect("WAITING_OWNER_UNAVAILABLE")
            return
        }
        when (first) {
            is ExternalWaitingRoute -> {
                if (!sameTarget(first.target)) {
                    channel.disconnect("WAITING_SERVER_UNAVAILABLE")
                    return
                }
                channel.first = null
                player.sendMessage(Component.text("已确认本次连接。请用 /server <服务器> 选择目标；入服权限仍需检查。"))
            }
            is LimboWaitingRoute -> {
                val target = first.choice.initialServer.orElse(null)
                if (target == null || !sameTarget(target)) {
                    channel.disconnect("INITIAL_SERVER_UNAVAILABLE")
                    return
                }
                // Target-directed exit restores the LimboAPI pipeline and fires a normal ServerPreConnectEvent.
                channel.initialTarget = target
                first.release(target)
            }
        }
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun transfer(event: ServerPreConnectEvent): EventTask = event({ deny(event) }) {
        val channel = players[event.player] ?: throw LoginFailure("UNASSOCIATED_PLAYER")
        val target = event.result.server.orElse(null)
        val first = channel.first
        if (first is ExternalWaitingRoute) {
            if (usable(channel, event.player) && sameTarget(first.target) && first.claim(event)) return@event unit()
            deny(event)
            if (event.originalServer === first.target && !first.entered.isDone && event.player.currentServer.isEmpty)
                channel.disconnect("WAITING_SERVER_UNAVAILABLE")
            else if (target != null && !reserved(target))
                observe("STOCK_TARGET_RESULT", channel, "target" to target.serverInfo.name, "disposition" to "DENIED",
                    "reason" to "IDENTITY_CONFIRMATION_REQUIRED")
            return@event unit()
        }
        if (!usable(channel, event.player) || first is LimboWaitingRoute && !first.releasing ||
            target == null || !sameTarget(target) || reserved(target) || reserved(event.originalServer)) {
            if (channel.transfer == null) core.invalidate(channel)
            deny(event)
            return@event unit()
        }
        val initial = channel.initialTarget
        channel.initialTarget = null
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
                    proxy.getServer(name).orElse(null)?.takeUnless(::reserved)?.let { return it }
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
                if (event.player.currentServer.isEmpty) channel.disconnect("INITIAL_ADMISSION_DENIED")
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
        val previous = event.previousServer.orElse(null)
        if (reserved(target)) {
            val first = channel?.first as? ExternalWaitingRoute
            if (channel == null || first == null || !usable(channel, player) || !sameTarget(target) || !first.connected(target, previous))
                rejectArrival(player, channel, target)
            return@event unit()
        }
        val transfer = approvedArrival(player, channel, target, previous)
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
            if (reserved(target)) {
                val first = channel?.first as? ExternalWaitingRoute
                if (channel == null || first == null || !usable(channel, player) || !sameTarget(target) || !first.arrived(actual, previous))
                    rejectArrival(player, channel, target)
                else waitingArrived(channel, first)
                return@post
            }
            val transfer = approvedArrival(player, channel, target, previous)
            if (channel == null || transfer == null || !transfer.connected || actual === transfer.previous) {
                rejectArrival(player, channel, target)
                return@post
            }
            transfer.settled.complete(true)
            (channel.first as? LimboWaitingRoute)?.let { first ->
                // The held stock first-route event can now finish with the already-connected target.
                // Stock returns ALREADY_CONNECTED without opening another backend socket.
                first.choice.setInitialServer(target)
                channel.first = null
                first.selected.complete(Unit)
            }
        }
    }

    private fun approvedArrival(player: Player, channel: Channel?, target: RegisteredServer, previous: RegisteredServer?): Transfer? {
        val transfer = channel?.transfer ?: return null
        return transfer.takeIf {
            usable(channel, player) && !it.settled.isDone &&
                it.target === target && it.previousServer === previous && sameTarget(target)
        }
    }

    private fun rejectArrival(player: Player, channel: Channel?, target: RegisteredServer) {
        if (channel == null) player.disconnect(unavailable) else channel.disconnect("UNVERIFIED_BACKEND_ARRIVAL")
        val reason = "UNVERIFIED_BACKEND_ARRIVAL"
        val name = target.serverInfo.name
        if (channel == null) observations.accept("STOCK_BACKEND_ARRIVAL_REJECTED", mapOf("target" to name, "reason" to reason))
        else observe("STOCK_BACKEND_ARRIVAL_REJECTED", channel, "target" to name, "reason" to reason)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun kicked(event: KickedFromServerEvent): EventTask = event({}) {
        val channel = players[event.player]
        if (reserved(event.server) && !event.kickedDuringServerConnect()) {
            // Fence this owner before Velocity handles the kick; no fallback from the waiting backend.
            event.result = KickedFromServerEvent.DisconnectPlayer.create(unavailable)
            channel?.disconnect("WAITING_SERVER_UNAVAILABLE")
            return@event unit()
        }
        if (channel == null) return@event unit()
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
        channel.first?.end(LoginFailure("CONNECTION_ENDED"))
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
        if (::plugin.isInitialized) {
            proxy.eventManager.unregisterListener(plugin, this)
            if (limbo != null) proxy.eventManager.unregisterListener(plugin, limbo)
        }
        if (commandRegistered) proxy.commandManager.unregister("laslog")
        limbo?.close()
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
    private fun reserved(target: RegisteredServer) = external?.serverInfo?.let {
        target.serverInfo.name.equals(it.name, ignoreCase = true) || target.serverInfo.address == it.address
    } == true
    private fun usable(channel: Channel, player: Player) = channel.isActive() && channel.isRegistered() && matches(channel, player)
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
