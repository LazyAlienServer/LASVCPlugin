package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.login.*
import com.velocitypowered.api.proxy.ProxyServer
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.function.BiConsumer

/** Provider-specific binaries implement this SPI;stock artifacts contain no experimental native classes. */
interface GatewayNativeProvider {
    val id: String
    fun prepare(proxy: ProxyServer, settings: GatewaySettings, observations: BiConsumer<String, Map<String, Any>>): GatewayPlatform
}

interface GatewayPlatform : AutoCloseable {
    val waiting: LoginWaiting
    fun register(owner: Any, core: LoginCoordinator, lifecycle: NativeConnectionLifecycle, services: Executor,
                 confirmations: ConfirmationPoller)
    fun confirmed(channel: LoginChannel)
    fun drainNativeEnds(): CompletionStage<Void>
}
