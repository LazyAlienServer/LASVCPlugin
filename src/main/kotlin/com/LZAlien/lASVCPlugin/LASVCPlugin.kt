package com.LZAlien.lASVCPlugin

import com.github.kittinunf.fuel.Fuel
import com.github.kittinunf.result.Result
import com.google.inject.Inject
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.plugin.Plugin
import com.velocitypowered.api.proxy.server.RegisteredServer
import net.kyori.adventure.text.Component
import org.slf4j.Logger
import java.util.UUID

@Plugin(
    id = "lasvcplugin",
    name = "LASVCPlugin",
    version = BuildConstants.VERSION,
    description = "A VC plugin for managing the proxy of LAS servers",
    url = "https://lazyalienserver.top/",
    authors = ["LAS_TEAM"]
)
class LASVCPlugin @Inject constructor(val logger: Logger) {

    val dataURL: String? = System.getenv("PlayerAuthURL") //http://127.0.0.1:4096/test_user

    @Subscribe
    fun onProxyInitialization(event: ProxyInitializeEvent) {
        logger.info("LAS Plugin loaded")
        if (dataURL==null) logger.error("The URL for obtaining player data has not been configured.\n")
    }

    @Subscribe
    fun onPlayerConnection(event: ServerPreConnectEvent){
        if(!verifyPlayerUUID(event.player.gameProfile.id,event.originalServer))
            event.player.disconnect(Component.text("You are not whitelisted on this server."))
    }

    fun verifyPlayerUUID(uuid: UUID, target: RegisteredServer): Boolean {
        if (dataURL==null) return false
        try {
            val result = Fuel.get(dataURL, listOf(Pair("uuid",uuid.toString()),Pair("originalServer",target.serverInfo.name))).responseString(charset = Charsets.UTF_8).third
            println(result.get())
            when (result) {
                is Result.Success -> {
                    val cleanResponse = result.value.trim()
                    // 严格匹配 "true"（忽略大小写），其他值（含 "false"）均视为 false
                    return cleanResponse.equals("true", ignoreCase = true)
                }
                is Result.Failure -> {
                    return false
                }
            }
        }catch (e: Exception){
            logger.warn("network error:",e)
        }
        return false
    }

}
