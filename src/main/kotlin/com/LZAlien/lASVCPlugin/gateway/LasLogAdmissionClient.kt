package com.LZAlien.lASVCPlugin.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.LZAlien.lASVCPlugin.gateway.login.TargetAdmission
import java.io.StringReader
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CompletableFuture

/** Requires a real LAS LOG connection ID from registration, never a locally invented session. */
class AdmissionRequest(
    val connectionId: String,
    val transferId: String,
    val transferSequence: Long,
    val targetServerId: String,
    val targetServerName: String? = null,
    val endpointRevision: Long? = null,
    val resolvedTarget: (String) -> java.util.concurrent.CompletionStage<Unit> = { CompletableFuture.completedFuture(Unit) },
) {
    init {
        listOf(connectionId, transferId, targetServerId).forEach {
            require(OPAQUE_ID.matches(it)) { "Gateway identifiers must be URL-safe opaque values" }
        }
        require(transferSequence in 1..9_007_199_254_740_991L) { "Transfer sequence must be a positive exact wire integer" }
    }

    override fun toString(): String = "AdmissionRequest(connectionId=$connectionId, transferId=$transferId, " +
        "transferSequence=$transferSequence, targetServerId=$targetServerId)"

    companion object {
        private val OPAQUE_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

/** Standalone draft-contract client; wired into the plugin only after connection registration exists. */
class LasLogAdmissionClient(
    private val gatewayBaseUri: URI,
    serviceHeaders: Map<String, String>,
    private val transport: GatewayHttpTransport,
    private val clock: Clock = Clock.systemUTC(),
) : TargetAdmission {
    private val credentialHeaders = serviceHeaders.toMap()

    init {
        require(gatewayBaseUri.isAbsolute && gatewayBaseUri.host != null) { "Gateway API URL must be absolute" }
        val loopback = gatewayBaseUri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
        require(gatewayBaseUri.scheme == "https" || (gatewayBaseUri.scheme == "http" && loopback)) {
            "Gateway service credentials require HTTPS (HTTP is permitted only for loopback development)"
        }
        require(gatewayBaseUri.rawQuery == null && gatewayBaseUri.rawFragment == null && gatewayBaseUri.rawUserInfo == null) {
            "Gateway API URL must not include query, fragment or user information"
        }
        require(credentialHeaders.isNotEmpty()) { "Dedicated gateway service credentials are required" }
        credentialHeaders.forEach { (key, value) ->
            require(Regex("[A-Za-z0-9-]+").matches(key) && value.isNotBlank() && '\r' !in value && '\n' !in value) {
                "Invalid gateway credential header"
            }
            require(key.lowercase(java.util.Locale.ROOT) !in setOf(
                "accept", "content-type", "content-length", "host", "connection", "idempotency-key",
            )) { "Gateway credentials must not override transport or operation headers" }
        }
    }

    override fun check(request: AdmissionRequest): CompletableFuture<AdmissionResult> {
        val uri = URI.create("${gatewayBaseUri.toASCIIString().trimEnd('/')}/connections/${request.connectionId}/admissions")
        val body = JsonObject().apply {
            addProperty("transferId", request.transferId)
            addProperty("transferSequence", request.transferSequence)
            addProperty("targetServerId", request.targetServerId)
        }
        return transport.postJson(uri, body.toString(), credentialHeaders + ("Idempotency-Key" to request.transferId))
            .handle { response, failure ->
                when {
                    failure != null -> AdmissionResult.Unavailable("REQUEST_FAILED")
                    response.statusCode() != 200 -> AdmissionResult.Unavailable("HTTP_${response.statusCode()}")
                    !response.headers().firstValue("Content-Type").orElse("")
                        .substringBefore(';').trim().equals("application/json", ignoreCase = true) ->
                        AdmissionResult.Unavailable("INVALID_CONTENT_TYPE")
                    else -> decode(response.body(), request)
                }
            }
    }

    private fun decode(body: String, request: AdmissionRequest): AdmissionResult = try {
        val reader = JsonReader(StringReader(body)).apply { strictness = Strictness.STRICT }
        val envelope = JsonParser.parseReader(reader).asJsonObject
        check(reader.peek() == JsonToken.END_DOCUMENT)
        string(envelope, "requestId")
        check(!envelope.has("error"))
        val data = envelope.getAsJsonObject("data")
        check(string(data, "connectionId") == request.connectionId)
        check(string(data, "transferId") == request.transferId)
        check(string(data, "targetServerId") == request.targetServerId)
        val sequence = data.getAsJsonPrimitive("transferSequence")
        check(sequence.isNumber && sequence.asString == request.transferSequence.toString())
        when (string(data, "decision")) {
            "DENY" -> {
                val reason = string(data, "reasonCode")
                check(Regex("[A-Z][A-Z0-9_]{0,127}").matches(reason))
                AdmissionResult.Denied(reason)
            }
            "ALLOW" -> {
                val decisionId = string(data, "decisionId")
                string(data, "authorizationRevision")
                val issued = Instant.parse(string(data, "issuedAt"))
                val expires = Instant.parse(string(data, "expiresAt"))
                val now = clock.instant()
                check(!issued.isAfter(now) && expires.isAfter(issued))
                if (!now.isBefore(expires)) AdmissionResult.Unavailable("ADMISSION_EXPIRED")
                else AdmissionResult.Allowed(decisionId, expires, data.get("executionVersion")?.let { value ->
                    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString || !Regex("0|[1-9][0-9]{0,18}").matches(value.asString)) throw IllegalArgumentException("Invalid execution version")
                    value.asString.toLong()
                })
            }
            else -> AdmissionResult.Unavailable("INVALID_DECISION")
        }
    } catch (_: Exception) {
        AdmissionResult.Unavailable("INVALID_RESPONSE")
    }

    private fun string(json: JsonObject, key: String): String {
        val value = json.getAsJsonPrimitive(key)
        check(value.isString && value.asString.isNotBlank())
        return value.asString
    }
}
