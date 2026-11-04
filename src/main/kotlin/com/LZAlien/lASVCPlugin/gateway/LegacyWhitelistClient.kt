package com.LZAlien.lASVCPlugin.gateway

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Transitional implementation for the existing PlayerAuthURL boolean contract. */
class LegacyWhitelistClient(
    private val endpoint: URI,
    private val transport: GatewayHttpTransport,
) {
    init {
        require(endpoint.isAbsolute && endpoint.host != null && endpoint.scheme in setOf("http", "https")) {
            "PlayerAuthURL must be an absolute HTTP(S) URL"
        }
        require(endpoint.rawUserInfo == null && endpoint.rawFragment == null && endpoint.rawQuery == null) {
            "PlayerAuthURL must not contain credentials, a fragment or preconfigured query parameters"
        }
    }

    fun check(uuid: UUID, targetServer: String): CompletableFuture<AdmissionResult> {
        val query = "uuid=${encode(uuid.toString())}&originalServer=${encode(targetServer)}"
        val uri = URI.create("${endpoint.toASCIIString()}?$query")
        return transport.get(uri).handle { response, failure ->
            when {
                failure != null -> AdmissionResult.Unavailable("REQUEST_FAILED")
                response.statusCode() != 200 -> AdmissionResult.Unavailable("HTTP_${response.statusCode()}")
                response.body().trim().equals("true", ignoreCase = true) -> AdmissionResult.Allowed()
                response.body().trim().equals("false", ignoreCase = true) -> AdmissionResult.Denied("ACCESS_DENIED")
                else -> AdmissionResult.Unavailable("INVALID_RESPONSE")
            }
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
}
