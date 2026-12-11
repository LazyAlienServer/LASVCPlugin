package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.LZAlien.lASVCPlugin.gateway.AdmissionRequest
import com.LZAlien.lASVCPlugin.gateway.AdmissionResult
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

class GatewayServiceCredential(internal val value: String) {
    init { require(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[A-Za-z0-9_-]{43}").matches(value)) }
    override fun toString() = "GatewayServiceCredential([redacted])"
}

/** Actual login/challenge/direct-admission HTTP adapter. No independent join-pass preparation. */
class HttpLoginBackend(
    private val base: URI,
    credential: GatewayServiceCredential,
    private val transport: GatewayHttpTransport,
    private val clock: Clock,
) : LoginBackend, NativeConnectionLifecycle, NativeClosureLookup, TargetAdmission, GatewayExecutionBackend, ScopedEndBackend {
    private val gson = GsonBuilder().serializeNulls().create()
    private val headers = mapOf("Authorization" to "Bearer ${credential.value}", "Accept" to "application/json")
    init {
        require(base.isAbsolute && base.host != null && base.rawUserInfo == null && base.rawQuery == null && base.rawFragment == null && base.path.endsWith("/"))
        require(base.scheme == "https" || (base.scheme == "http" && base.host in setOf("127.0.0.1", "localhost", "[::1]")))
    }
    override fun decideAttempt(request: AttemptRequest): CompletionStage<AttemptDecision> {
        val body = JsonObject().apply {
            addProperty("operationId", request.operationId.toString()); addProperty("gatewayConnectionId", request.nativeHandle.toString()); add("hello", gson.toJsonTree(request.hello))
        }
        return post("login-attempts", request.operationId, body, 201) { data ->
            operation(data, request.operationId)
            if (uuid(data, "gatewayConnectionId") != request.nativeHandle || text(data, "exactName") != request.hello.exactName) invalid()
            val expiry = instant(data, "expiresAt"); val issued = instant(data, "issuedAt")
            if (issued.isAfter(clock.instant()) || !clock.instant().isBefore(expiry) || !issued.isBefore(expiry)) invalid()
            AttemptDecision(request.operationId, request.nativeHandle, id(data, "attemptId"), text(data, "exactName"),
                RoutingMethod.valueOf(text(data, "routingMethod")), AuthenticationMode.valueOf(text(data, "selectedMode")), nullableUuid(data, "expectedPremiumUuid"), expiry)
        }
    }
    override fun recordOutcome(request: OutcomeRequest): CompletionStage<OutcomeReceipt> {
        if (request.identity.sequence !in 1..MAX_SEQUENCE) return failed("INVALID_NATIVE_SEQUENCE")
        val body = JsonObject().apply { addProperty("operationId", request.operationId.toString()); add("identity", gson.toJsonTree(request.identity)) }
        return post("login-attempts/${safeId(request.attemptId)}/outcome", request.operationId, body, 200) { data ->
            operation(data, request.operationId)
            if (id(data, "attemptId") != request.attemptId || uuid(data, "nativeHandle") != request.identity.nativeHandle || number(data, "nativeSequence") != request.identity.sequence) invalid()
            OutcomeReceipt(request.operationId, request.attemptId, request.identity.nativeHandle, request.identity.sequence)
        }
    }
    override fun registerConnection(request: RegistrationRequest): CompletionStage<RegisteredConnection> {
        safeId(request.attemptId)
        return post("connections", request.operationId, gson.toJsonTree(request).asJsonObject, 201) { data ->
            operation(data, request.operationId)
            if (id(data, "attemptId") != request.attemptId || uuid(data, "nativeHandle") != request.original.nativeHandle
                || uuid(data, "effectiveUuid") != request.effective.uuid || text(data, "mode") != request.effective.mode.name) invalid()
            RegisteredConnection(request.operationId, request.attemptId, request.original.nativeHandle, id(data, "connectionId"), request.effective.mode,
                request.effective.uuid, ConfirmationRequirement.valueOf(text(data, "confirmationRequirement")), version(data, "stateVersion"))
        }
    }
    override fun readConnection(request: ConnectionRead): CompletionStage<ConnectionState> = response(
        transport.get(base.resolve("connections/${safeId(request.connectionId)}"), headers + ("X-Operation-Id" to request.operationId.toString())), 200,
    ) { data ->
        operation(data, request.operationId)
        if (id(data, "connectionId") != request.connectionId) invalid()
        val state = RemoteConnectionState.valueOf(text(data, "state"))
        val pendingDeadline = instant(data, "expiresAt")
        if (state == RemoteConnectionState.AWAITING_CONFIRMATION && !clock.instant().isBefore(pendingDeadline)) invalid()
        ConnectionState(request.operationId, request.connectionId, uuid(data, "nativeHandle"), version(data, "stateVersion"), state, boolean(data, "offlineSessionReady"))
    }
    override fun endConnection(request: EndConnectionRequest): CompletionStage<Unit> {
        reason(request.reason)
        val body = JsonObject().apply { addProperty("operationId", request.operationId.toString()); addProperty("nativeHandle", request.nativeHandle.toString()); addProperty("reason", request.reason) }
        return post("connections/${safeId(request.connectionId)}/end", request.operationId, body, 200) { data ->
            operation(data, request.operationId)
            if (id(data, "connectionId") != request.connectionId || uuid(data, "nativeHandle") != request.nativeHandle || text(data, "state") != "ENDED") invalid()
            Unit
        }
    }
    override fun endNativeConnection(request: NativeConnectionEnd): CompletionStage<Unit> {
        reason(request.reason)
        if (request.sequence != null && request.sequence !in 1..MAX_SEQUENCE) return failed("INVALID_NATIVE_SEQUENCE")
        val body = gson.toJsonTree(request).asJsonObject.apply { remove("nativeHandle") }
        return post("native-connections/${request.nativeHandle}/end", request.operationId, body, 200) { data ->
            operation(data, request.operationId)
            if (uuid(data, "nativeHandle") != request.nativeHandle || text(data, "state") != "ENDED") invalid()
            Unit
        }
    }
    override fun physicalClosure(nativeHandle: UUID): CompletionStage<Boolean> = response(
        transport.get(base.resolve("native-connections/$nativeHandle/closure"), headers), 200,
    ) { data ->
        if (uuid(data, "nativeHandle") != nativeHandle) invalid()
        when (text(data, "state")) {
            "PHYSICAL_CLOSED" -> { instant(data, "acceptedAt"); true }
            "UNKNOWN" -> { if (!data.has("acceptedAt") || !data["acceptedAt"].isJsonNull) invalid(); false }
            else -> invalid()
        }
    }
    override fun issueChallenge(request: ChallengeRequest): CompletionStage<ChallengeOffer> =
        post("connections/${safeId(request.connectionId)}/challenges", request.operationId, gson.toJsonTree(request).asJsonObject.apply { remove("connectionId") }, 201) { data ->
            operation(data, request.operationId)
            if (id(data, "connectionId") != request.connectionId) invalid()
            val expiry = instant(data, "expiresAt")
            if (!clock.instant().isBefore(expiry) || expiry.isAfter(clock.instant().plusSeconds(300))) invalid()
            val challengeId = id(data, "challengeId")
            val url = if (!data.has("confirmationUrl") || data["confirmationUrl"].isJsonNull) null else URI.create(text(data, "confirmationUrl"))
            if (text(data, "secretDelivery") != if (url == null) "ALREADY_DELIVERED" else "FIRST_DELIVERY") invalid()
            if (url != null && (url.scheme != "https" || url.host == null || url.rawUserInfo != null || url.rawQuery != null || url.path != "/minecraft-confirm"
                    || !Regex("token=$challengeId\\.[A-Za-z0-9_-]{43}").matches(url.rawFragment ?: ""))) invalid()
            val purpose = ConfirmationRequirement.valueOf(text(data, "purpose"))
            if (purpose == ConfirmationRequirement.NONE || !Regex("[A-Za-z0-9_]{1,16}").matches(text(data, "exactName"))) invalid()
            ChallengeOffer(request.operationId, request.connectionId, challengeId, purpose,
                AuthenticationMode.valueOf(text(data, "mode")), text(data, "exactName"), expiry, url?.let(::ConfirmationLink))
        }
    override fun check(request: AdmissionRequest): CompletionStage<AdmissionResult> {
        val transfer = UUID.fromString(safeId(request.transferId))
        val body = JsonObject().apply {
            addProperty("transferId", transfer.toString()); addProperty("transferSequence", request.transferSequence)
            if (request.targetServerName == null) addProperty("targetServerId", safeId(request.targetServerId))
            else { addProperty("targetServerName", request.targetServerName); addProperty("endpointRevision", request.endpointRevision.toString()) }
        }
        return post<AdmissionResult>("connections/${safeId(request.connectionId)}/admissions", transfer, body, 200) { data ->
            if (uuid(data, "transferId") != transfer || id(data, "connectionId") != request.connectionId || number(data, "transferSequence") != request.transferSequence) invalid()
            if (request.targetServerName == null) { if (id(data, "targetServerId") != request.targetServerId) invalid() }
            else if (text(data, "targetServerName") != request.targetServerName || version(data, "endpointRevision") != request.endpointRevision || id(data, "targetServerId") != request.targetServerId) invalid()
            val issued = instant(data, "issuedAt"); val expires = instant(data, "expiresAt")
            if (issued.isAfter(clock.instant()) || !issued.isBefore(expires) || !clock.instant().isBefore(expires) || !Regex("[0-9a-f]{64}").matches(text(data, "authorizationRevision"))) invalid()
            val decision = id(data, "decisionId")
            when (text(data, "decision")) {
                "ALLOW" -> { if (!data.has("reasonCode") || !data["reasonCode"].isJsonNull) invalid(); AdmissionResult.Allowed(decision, expires, version(data, "executionVersion")) }
                "DENY" -> { val reason = text(data, "reasonCode"); if (!Regex("[A-Z][A-Z0-9_]{0,63}").matches(reason)) invalid(); AdmissionResult.Denied(reason) }
                else -> invalid()
            }
        }.handle { value, failure ->
            if (failure == null) value else {
                var cause = failure
                while (cause.cause != null && cause !is LoginFailure) cause = cause.cause!!
                AdmissionResult.Unavailable((cause as? LoginFailure)?.reasonCode ?: "GATEWAY_BACKEND_UNAVAILABLE")
            }
        }
    }

    override fun pollExecution(wait: Duration, limit: Int): CompletionStage<List<ExecutionCommand>> {
        require(!wait.isNegative && wait <= Duration.ofSeconds(20) && limit in 1..100)
        return response(transport.get(base.resolve("execution-commands?waitMillis=${wait.toMillis()}&limit=$limit"), headers), 200) { data ->
            val rows = data.get("commands") ?: invalid()
            if (!rows.isJsonArray || rows.asJsonArray.size() > limit) invalid()
            rows.asJsonArray.map { element ->
                if (!element.isJsonObject) invalid()
                val row = element.asJsonObject
                if (row.keySet() != setOf("commandId", "connectionId", "nativeHandle", "targetServerId", "executionVersion", "action", "reasonCode", "createdAt") || !row.has("targetServerId")) invalid()
                val reason = text(row, "reasonCode"); if (!Regex("[A-Z][A-Z0-9_]{0,63}").matches(reason)) invalid()
                ExecutionCommand(uuid(row, "commandId"), id(row, "connectionId"), uuid(row, "nativeHandle"), nullableUuid(row, "targetServerId")?.toString(), version(row, "executionVersion"), ExecutionAction.valueOf(text(row, "action")), reason, instant(row, "createdAt"))
            }.also { if (it.map { command -> command.commandId }.toSet().size != it.size) invalid() }
        }
    }
    override fun acknowledgeExecution(command: ExecutionCommand, ack: ExecutionAck): CompletionStage<Unit> {
        if (ack.connectionId != command.connectionId || ack.nativeHandle != command.nativeHandle || ack.executionVersion != command.executionVersion || !ack.oldTransfersSettled) return failed("EXECUTION_OWNER_MISMATCH")
        val body = gson.toJsonTree(ack).asJsonObject.apply {
            addProperty("executionVersion", ack.executionVersion.toString())
            if (ack.activeExecutionVersion != null) addProperty("activeExecutionVersion", ack.activeExecutionVersion.toString())
        }
        return response(transport.postJson(base.resolve("execution-commands/${command.commandId}/ack"), gson.toJson(body), headers), 200) { data ->
            if (uuid(data, "commandId") != command.commandId || version(data, "executionVersion") != command.executionVersion || text(data, "state") != "APPLIED" || text(data, "outcome") !in setOf(ack.outcome, "NATIVE_CLOSED")) invalid()
            Unit
        }
    }
    override fun pollScoped(limit: Int): CompletionStage<List<ScopedEndCommand>> {
        require(limit in 1..100)
        return response(transport.get(base.resolve("scoped-end-commands?limit=$limit"),headers),200){data->
            val rows=data.get("commands") ?: invalid();if(!rows.isJsonArray || rows.asJsonArray.size()>limit)invalid()
            rows.asJsonArray.map{element->if(!element.isJsonObject)invalid();val r=element.asJsonObject
                if(r.keySet()!=setOf("operationId","connectionId","nativeHandle","serverId","transferId","transferSequence","executionVersion","authorizeUntil"))invalid()
                ScopedEndCommand(uuid(r,"operationId"),id(r,"connectionId"),uuid(r,"nativeHandle"),id(r,"serverId"),uuid(r,"transferId"),version(r,"transferSequence"),version(r,"executionVersion"),instant(r,"authorizeUntil"))
            }.also{rows->if(rows.map{it.operationId}.toSet().size!=rows.size)invalid()}
        }
    }
    override fun claimScoped(command:ScopedEndCommand, proof:ScopedEndProof):CompletionStage<ScopedEndClaim> =
        response(transport.postJson(base.resolve("scoped-end-commands/${command.operationId}/claim"),gson.toJson(proof),headers),200){data->
            if(data.keySet()!=setOf("operationId","allowed","expiresAt") || uuid(data,"operationId")!=command.operationId || !data["allowed"].isJsonPrimitive || !data["allowed"].asJsonPrimitive.isBoolean)invalid()
            val allowed=data["allowed"].asBoolean;val expires=if(data["expiresAt"].isJsonNull)null else instant(data,"expiresAt")
            if(allowed && (expires==null || !clock.instant().isBefore(expires) || expires.isAfter(command.authorizeUntil)))invalid()
            ScopedEndClaim(command.operationId,allowed,expires)
        }
    override fun receiptScoped(command:ScopedEndCommand, receipt:ScopedEndReceipt):CompletionStage<Unit> =
        response(transport.postJson(base.resolve("scoped-end-commands/${command.operationId}/receipt"),gson.toJson(receipt),headers),200){data->
            if(uuid(data,"operationRef")!=command.operationId || text(data,"state") !in setOf("NO_ACTION","EXECUTED","UNCERTAIN"))invalid();Unit
        }
    override fun readScoped(command:ScopedEndCommand):CompletionStage<ScopedEndRead> =
        transport.get(base.resolve("scoped-end-commands/${command.operationId}"),headers).handle { response, failure ->
            if (failure != null) throw LoginFailure("GATEWAY_BACKEND_UNAVAILABLE")
            if (response.statusCode() == 404) readScopedAbsence(response)
            else decodeResponse(response, 200) { data ->
                if(uuid(data,"operationRef")!=command.operationId)invalid();val state=text(data,"state")
                if(state !in setOf("PENDING","CLAIMED","NO_ACTION","EXECUTED","UNCERTAIN"))invalid();ScopedEndStatus(command.operationId,state)
            }
        }

    internal fun acquireActivity(): CompletableFuture<ActivitySession> = activityPost("session", "{}") { data ->
        val interval = number(data, "heartbeatSeconds")
        if (interval !in 30..60) invalid()
        ActivitySession(uuid(data, "generation"), interval.toInt(), uuid(data, "freshnessToken"))
    }

    internal fun publishActivity(body: String): CompletableFuture<UUID> = activityPost("heartbeat", body) { data ->
        uuid(data, "freshnessToken")
    }

    private fun <T> activityPost(path: String, body: String, decode: (JsonObject) -> T): CompletableFuture<T> =
        transport.postJson(base.resolve("activity/$path"), body, headers).thenApply { response ->
            if (response.statusCode() != 200) throw ActivityHttpStatus(response.statusCode())
            decodeResponse(response, 200, decode)
        }

    private fun readScopedAbsence(response: HttpResponse<String>): ScopedEndRead.Absent {
        try {
            val mediaType = response.headers().allValues("Content-Type").singleOrNull()?.substringBefore(';')?.trim()
            if (!mediaType.equals("application/json", ignoreCase = true)) invalid()
            val envelope = strictJson(response.body())
            val error = envelope.getAsJsonObject("error") ?: invalid()
            if (text(error, "code") != "RESOURCE_NOT_FOUND") invalid()
            if (envelope.size() != 2 || text(envelope, "requestId").isBlank() || text(error, "message").isBlank()) invalid()
            val fields = error.get("fields")
            if (error.size() != (if (fields == null) 2 else 3)) invalid()
            if (fields != null) {
                if (!fields.isJsonArray) invalid()
                for (element in fields.asJsonArray) {
                    if (!element.isJsonObject) invalid()
                    val field = element.asJsonObject
                    if (field.size() != 3 || text(field, "field").isBlank() || text(field, "code").isBlank() || text(field, "message").isBlank()) invalid()
                }
            }
            return ScopedEndRead.Absent
        } catch (known: LoginFailure) { throw known }
        catch (invalid: Exception) { throw LoginFailure("INVALID_BACKEND_RESPONSE") }
    }

    private fun <T> post(path: String, operation: UUID, body: JsonObject, status: Int, decode: (JsonObject) -> T): CompletionStage<T> =
        response(transport.postJson(base.resolve(path), gson.toJson(body), headers + ("Idempotency-Key" to operation.toString())), status, decode)

    private fun <T> response(source: CompletableFuture<HttpResponse<String>>, status: Int, decode: (JsonObject) -> T): CompletionStage<T> = source.handle { response, failure ->
        if (failure != null) throw LoginFailure("GATEWAY_BACKEND_UNAVAILABLE")
        decodeResponse(response, status, decode)
    }

    private fun <T> decodeResponse(response: HttpResponse<String>, status: Int, decode: (JsonObject) -> T): T {
        try {
            if (!response.headers().firstValue("Content-Type").orElse("").lowercase().startsWith("application/json")) invalid()
            val envelope = strictJson(response.body())
            if (response.statusCode() != status) {
                val error = envelope.getAsJsonObject("error")
                val code = text(error, "code")
                throw LoginFailure(if (code in ERROR_CODES) code else "GATEWAY_BACKEND_UNAVAILABLE")
            }
            text(envelope, "requestId")
            return decode(envelope.getAsJsonObject("data") ?: invalid())
        } catch (known: LoginFailure) { throw known }
        catch (invalid: Exception) { throw LoginFailure("INVALID_BACKEND_RESPONSE") }
    }
    private fun strictJson(value: String): JsonObject {
        JsonReader(StringReader(value)).use { reader ->
            reader.strictness = Strictness.STRICT
            var nodes = 0
            fun read(depth: Int): JsonElement {
                if (depth > 16 || ++nodes > 2048) invalid()
                return when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> JsonObject().also { objectValue ->
                        reader.beginObject(); val names = mutableSetOf<String>()
                        while (reader.hasNext()) { val name = reader.nextName(); if (!names.add(name)) invalid(); objectValue.add(name, read(depth + 1)) }; reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> JsonArray().also { array -> reader.beginArray(); while (reader.hasNext()) array.add(read(depth + 1)); reader.endArray() }
                    JsonToken.STRING -> JsonPrimitive(reader.nextString())
                    JsonToken.NUMBER -> { val raw = reader.nextString(); if (!Regex("-?(0|[1-9][0-9]*)").matches(raw)) invalid(); JsonPrimitive(BigInteger(raw)) }
                    JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                    JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                    else -> invalid()
                }
            }
            val root = read(0)
            if (!root.isJsonObject || reader.peek() != JsonToken.END_DOCUMENT) invalid()
            return root.asJsonObject
        }
    }
    private fun operation(data: JsonObject, expected: UUID) { if (uuid(data, "operationId") != expected) invalid() }
    private fun text(data: JsonObject, field: String): String {
        val value = data.get(field) ?: invalid()
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) invalid()
        return value.asString
    }
    private fun id(data: JsonObject, field: String) = safeId(text(data, field))
    private fun uuid(data: JsonObject, field: String): UUID = UUID.fromString(id(data, field))
    private fun nullableUuid(data: JsonObject, field: String): UUID? = if (!data.has(field) || data[field].isJsonNull) null else uuid(data, field)
    private fun instant(data: JsonObject, field: String): Instant = Instant.parse(text(data, field))
    private fun boolean(data: JsonObject, field: String): Boolean { val value = data.get(field) ?: invalid(); if (!value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) invalid(); return value.asBoolean }
    private fun version(data: JsonObject, field: String): Long { val value = text(data, field); if (!Regex("0|[1-9][0-9]{0,18}").matches(value)) invalid(); return value.toLong() }
    private fun number(data: JsonObject, field: String): Long { val value = data.get(field) ?: invalid(); if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) invalid(); return value.asBigInteger.longValueExact().also { if (it !in 1..MAX_SEQUENCE) invalid() } }
    private fun safeId(value: String): String { if (!Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(value)) invalid(); return value }
    private fun reason(value: String) { if (!Regex("[A-Z0-9_]{1,64}").matches(value)) throw LoginFailure("INVALID_END_REASON") }
    private fun invalid(): Nothing = throw LoginFailure("INVALID_BACKEND_RESPONSE")
    private fun <T> failed(reason: String): CompletionStage<T> = CompletableFuture.failedFuture(LoginFailure(reason))
    companion object {
        private const val MAX_SEQUENCE = 9_007_199_254_740_991L
        private val ERROR_CODES = setOf("INVALID_REQUEST", "AUTHENTICATION_REQUIRED", "ACCESS_DENIED", "RESOURCE_NOT_FOUND", "STATE_CONFLICT", "IDEMPOTENCY_CONFLICT",
            "UUID_SOURCE_UNSUPPORTED", "PROFILE_LOOKUP_UNAVAILABLE", "ATTEMPT_EXPIRED", "ADMISSION_NO_LONGER_VALID", "CONNECTION_ENDED", "IDENTITY_EVIDENCE_MISMATCH", "AUTHORIZATION_STATE_UNAVAILABLE", "SSO_STATE_UNAVAILABLE", "SSO_ACCESS_DENIED", "PLATFORM_ACCESS_SUSPENDED", "CHALLENGE_UNAVAILABLE", "CHALLENGE_EXPIRED", "CHALLENGE_USED", "IDENTITY_UNAVAILABLE", "ONBOARDING_REQUIRED")
    }
}
