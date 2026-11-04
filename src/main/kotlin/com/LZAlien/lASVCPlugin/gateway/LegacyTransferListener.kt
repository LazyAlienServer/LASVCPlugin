package com.LZAlien.lASVCPlugin.gateway

import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.PostOrder
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.proxy.Player
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.slf4j.Logger

/** Archived transitional listener;not registered by the new plugin entry. */
class LegacyTransferListener(val logger: Logger) {

    private val transfers = ConnectionTransfers<Player>()
    @Volatile private var client: LegacyWhitelistClient? = null
    private var transport: GatewayHttpTransport? = null

    internal constructor(logger: Logger, legacyClient: LegacyWhitelistClient, http: GatewayHttpTransport) : this(logger) {
        client = legacyClient
        transport = http
    }

    @Subscribe(order = PostOrder.LAST)
    fun onPlayerConnection(event: ServerPreConnectEvent): EventTask? {
        // Even a new request denied upstream supersedes an older in-flight request for this player.
        val selected = event.result.server.orElse(null)
        val ticket = transfers.begin(event.player, selected?.serverInfo?.name ?: event.originalServer.serverInfo.name)
        if (!event.result.isAllowed || selected == null) return null
        val target = selected
        val activeClient = client
        if (activeClient == null) {
            deny(event, unavailable = true)
            return null
        }
        val completed = activeClient.check(event.player.uniqueId, target.serverInfo.name).handle { result, failure ->
            val applied = transfers.applyIfCurrent(ticket) {
                if (!event.player.isActive || !event.result.isAllowed || event.result.server.orElse(null) != target) {
                    event.result = ServerPreConnectEvent.ServerResult.denied()
                } else {
                    when {
                        failure != null || result is AdmissionResult.Unavailable -> {
                            logger.warn("Player whitelist request unavailable; refusing the new transfer")
                            deny(event, unavailable = true)
                        }
                        result is AdmissionResult.Allowed -> {
                            event.result = ServerPreConnectEvent.ServerResult.allowed(target)
                        }
                        else -> deny(event, unavailable = false)
                    }
                }
            }
            if (!applied) event.result = ServerPreConnectEvent.ServerResult.denied()
            Unit
        }
        return EventTask.resumeWhenComplete(completed)
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) = transfers.end(event.player)

    @Subscribe
    fun onShutdown(event: ProxyShutdownEvent) {
        client = null
        transfers.clear()
        transport?.shutdown()
    }

    private fun deny(event: ServerPreConnectEvent, unavailable: Boolean) {
        event.result = ServerPreConnectEvent.ServerResult.denied()
        val url = "https://lzalien.org/"
        val message = if (unavailable) "认证服务暂时不可用，无法连接到目标服务器\n"
        else "无法进入目标服务器，请完成网页登录或检查入服资格\n"
        val reason = Component.text(message)
            .append(Component.text("点击这里打开认证页面")
                .color(NamedTextColor.AQUA)
                .decorate(TextDecoration.UNDERLINED)
                .clickEvent(ClickEvent.openUrl(url)))
            .append(Component.text("\n无法点击时，请复制：\n$url"))
        // Refusing B must not disconnect a player who is already connected to A.
        if (event.previousServer != null) event.player.sendMessage(reason)
        else event.player.disconnect(reason)
    }

}
