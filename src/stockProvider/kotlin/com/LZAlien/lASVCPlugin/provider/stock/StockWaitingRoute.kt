package com.LZAlien.lASVCPlugin.provider.stock

import com.LZAlien.lASVCPlugin.gateway.login.LoginFailure
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.server.RegisteredServer
import java.util.concurrent.CompletableFuture

internal sealed class StockWaitingRoute(val choice: PlayerChooseInitialServerEvent) {
    val entered = CompletableFuture<Unit>()
    val selected = CompletableFuture<Unit>()
    abstract fun isHere(player: Player): Boolean

    fun end(failure: LoginFailure) {
        entered.completeExceptionally(failure)
        selected.completeExceptionally(failure)
    }
}

/** Only the first route can reach the exact reserved backend; it never carries a gameplay permit. */
internal class ExternalWaitingRoute(choice: PlayerChooseInitialServerEvent, val target: RegisteredServer) : StockWaitingRoute(choice) {
    private var claimed = false
    private var connected = false
    private var arrival: ServerConnection? = null

    fun select() {
        choice.setInitialServer(target)
        selected.complete(Unit)
    }

    fun claim(event: ServerPreConnectEvent): Boolean {
        if (!selected.isDone || entered.isDone || claimed || event.originalServer !== target ||
            event.result.server.orElse(null) !== target || event.previousServer != null || event.player.currentServer.isPresent) return false
        claimed = true
        return true
    }

    fun connected(server: RegisteredServer, previous: RegisteredServer?): Boolean {
        if (!claimed || entered.isDone || connected || server !== target || previous != null) return false
        connected = true
        return true
    }

    fun arrived(server: ServerConnection, previous: RegisteredServer?): Boolean {
        if (!connected || entered.isDone || arrival != null || server.server !== target || previous != null) return false
        arrival = server
        return true
    }

    override fun isHere(player: Player): Boolean = arrival != null && player.currentServer.orElse(null) === arrival
}
