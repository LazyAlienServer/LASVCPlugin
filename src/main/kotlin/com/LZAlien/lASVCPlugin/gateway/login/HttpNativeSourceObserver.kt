package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.google.gson.JsonObject
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.Executor

/** Explicit deployment trust, never inferred from a public forwarded-address getter. */
class HttpNativeSourceObserver private constructor(
    private val base: URI, private val credential: GatewayServiceCredential,
    private val transport: GatewayHttpTransport, private val services: Executor,
    private val authority: String, private val provenance: String, private val proxyPeers: Set<String>,
) : NativeSourceObserver {
    override fun observed(handle: UUID, attemptId: String, socketPeer: InetSocketAddress, playerPeer: InetSocketAddress) {
        if (socketPeer.isUnresolved || playerPeer.isUnresolved) return
        val socket = SourceAddressLiteral.observed(socketPeer.address)
        val player = SourceAddressLiteral.observed(playerPeer.address)
        if (provenance == "DIRECT" && socket != player) return
        if (provenance == "TRUSTED_PROXY" && (socket !in proxyPeers || socket == player)) return
        val id = try { UUID.fromString(attemptId).toString() } catch (_: IllegalArgumentException) { return }
        val body = JsonObject().apply {
            addProperty("nativeHandle", handle.toString()); addProperty("provenance", provenance)
            addProperty("authorityId", authority); addProperty("socketPeer", socket); addProperty("playerAddress", player)
        }.toString()
        // Queue capacity/rejection/remote failure never changes login or logs body/addresses.
        try { services.execute { try {
            transport.postJson(base.resolve("login-attempts/$id/source"), body,
                mapOf("Authorization" to "Bearer ${credential.value}", "Accept" to "application/json"))
                .whenComplete { _, _ -> Unit }
        } catch (_: RuntimeException) { } } } catch (_: RuntimeException) { }
    }
    companion object {
        /** Empty/unknown settings disable reporting; no production network trust is invented. */
        @JvmStatic fun configured(base: URI, credential: GatewayServiceCredential, transport: GatewayHttpTransport,
                                  services: Executor, environment: Map<String,String>, proxyProtocol: Boolean): NativeSourceObserver {
            val mode = environment["LASLOG_SOURCE_PROVENANCE"] ?: return NativeSourceObserver { _, _, _, _ -> }
            val authority = environment["LASLOG_SOURCE_AUTHORITY"] ?: return NativeSourceObserver { _, _, _, _ -> }
            if (!Regex("[A-Za-z0-9._-]{1,64}").matches(authority)) return NativeSourceObserver { _, _, _, _ -> }
            if (mode == "DIRECT" && !proxyProtocol) return HttpNativeSourceObserver(base,credential,transport,services,authority,mode,emptySet())
            if (mode != "TRUSTED_PROXY" || !proxyProtocol) return NativeSourceObserver { _, _, _, _ -> }
            val raw = environment["LASLOG_SOURCE_PROXY_PEERS"] ?: return NativeSourceObserver { _, _, _, _ -> }
            val peers = raw.split(',').map(String::trim).filter(String::isNotEmpty)
            if (peers.isEmpty() || peers.size > 256) return NativeSourceObserver { _, _, _, _ -> }
            val parsed = peers.map { SourceAddressLiteral.parse(it) ?: return NativeSourceObserver { _, _, _, _ -> } }
            return HttpNativeSourceObserver(base,credential,transport,services,authority,mode,parsed.toSet())
        }
    }
    override fun toString() = "HttpNativeSourceObserver[REDACTED]"
}
