package com.LZAlien.lASVCPlugin.provider.stock

import com.LZAlien.lASVCPlugin.gateway.login.LoginFailure
import com.velocitypowered.api.command.CommandMeta
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.server.RegisteredServer
import net.elytrium.limboapi.api.Limbo
import net.elytrium.limboapi.api.LimboFactory
import net.elytrium.limboapi.api.LimboSessionHandler
import net.elytrium.limboapi.api.chunk.Dimension
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent
import net.elytrium.limboapi.api.player.GameMode
import net.elytrium.limboapi.api.player.LimboPlayer

// Keep Limbo-only signatures off the stock listener so Velocity can load it without LimboAPI.
internal class StockLimbo(instance: Any, private val associate: (Player) -> EventTask) : AutoCloseable {
    private val factory = instance as LimboFactory
    private var world: Limbo? = null

    @Subscribe(priority = Short.MIN_VALUE)
    fun associate(event: LoginLimboRegisterEvent): EventTask = associate(event.player)

    fun configure(readTimeout: Int, meta: CommandMeta, command: SimpleCommand) {
        world = factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END, 0.0, 64.0, 0.0, 0f, 0f))
            .setName("LASLOG confirmation").setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2)
            .setReadTimeout(readTimeout).registerCommand(meta, command)
    }

    fun route(event: PlayerChooseInitialServerEvent) = LimboWaitingRoute(event, checkNotNull(world))

    override fun close() { world?.dispose() }
}

internal class LimboWaitingRoute(choice: PlayerChooseInitialServerEvent, private val world: Limbo) : StockWaitingRoute(choice) {
    private var occupant: LimboPlayer? = null
    var releasing = false
        private set

    fun spawn(player: Player, post: (() -> Unit) -> Unit, ready: () -> Unit) {
        world.spawnPlayer(player, object : LimboSessionHandler {
            override fun onSpawn(server: Limbo, joined: LimboPlayer) = post {
                if (entered.isDone) return@post
                if (joined.proxyPlayer !== player) {
                    entered.completeExceptionally(LoginFailure("WAITING_OWNER_UNAVAILABLE"))
                    return@post
                }
                occupant = joined
                joined.disableFalling()
                ready()
            }
        })
    }

    override fun isHere(player: Player): Boolean = !releasing && occupant?.proxyPlayer === player

    fun release(target: RegisteredServer) {
        releasing = true
        checkNotNull(occupant).disconnect(target)
    }
}
