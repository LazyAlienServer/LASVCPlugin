package com.LZAlien.lASVCPlugin

import com.LZAlien.lASVCPlugin.gateway.runtime.GatewayRuntime
import com.LZAlien.lASVCPlugin.gateway.runtime.GatewaySettings
import com.google.gson.Gson
import com.google.inject.Inject
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.PreLoginEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.Dependency
import com.velocitypowered.api.plugin.Plugin
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import net.kyori.adventure.text.Component
import org.slf4j.Logger
import java.nio.file.Path

@Plugin(id = "lasvcplugin", name = "LASVCPlugin", version = BuildConstants.VERSION,
    description = "LASLOG connection confirmation and current target admission",
    url = "https://lazyalienserver.top/", authors = ["LAS_TEAM"],
    dependencies = [Dependency(id = "limboapi", optional = true)])
class LASVCPlugin @Inject constructor(
    private val proxy: ProxyServer, private val logger: Logger, @DataDirectory private val directory: Path,
) {
    @Volatile private var runtime: GatewayRuntime? = null
    private val json = Gson()

    @Subscribe fun initialize(event: ProxyInitializeEvent) {
        try {
            val settings = GatewaySettings.load(directory.resolve("gateway.properties"))
            val active = GatewayRuntime.start(this, proxy, settings, System.getenv()) { kind, fields ->
                // No names,click URLs,credential values or response bodies enter normal logs.
                if (kind.endsWith("UNCONFIRMED")) logger.warn("LASLOG gateway operation unconfirmed: {}", kind)
                val allowed = setOf("handle", "ownerThread", "registered", "phase", "target", "disposition",
                    "eventKind", "associated", "sequence", "outcome", "endStatus", "success", "reason", "mode", "source")
                logger.info("LASLOG_GATEWAY {}", json.toJson(mapOf("kind" to kind) + fields.filterKeys { it in allowed }))
            }
            runtime = active
            logger.info("LASLOG gateway started with native provider {} and Velocity endpoint discovery", active.providerId)
        } catch (_: Throwable) {
            logger.error("LASLOG gateway startup failed; check gateway.properties,credential environment,native provider and provisioned journal. New login/transfers are refused.")
        }
    }

    @Subscribe(priority = Short.MAX_VALUE) fun unavailable(event: PreLoginEvent) {
        if (runtime == null) event.result = PreLoginEvent.PreLoginComponentResult.denied(Component.text("LASLOG gateway unavailable"))
    }

    @Subscribe(priority = Short.MAX_VALUE) fun unavailable(event: ServerPreConnectEvent) {
        if (runtime == null) event.result = ServerPreConnectEvent.ServerResult.denied()
    }

    @Subscribe fun shutdown(event: ProxyShutdownEvent): EventTask? {
        val active = runtime ?: return null
        runtime = null
        return EventTask.resumeWhenComplete(active.shutdown().toCompletableFuture())
    }
}
