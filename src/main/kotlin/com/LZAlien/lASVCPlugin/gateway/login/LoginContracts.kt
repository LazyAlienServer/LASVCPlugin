package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.AdmissionRequest
import com.LZAlien.lASVCPlugin.gateway.AdmissionResult
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

/** Internal adapter contracts, not a claim that the proposed LASLOG wire API exists. */
enum class UuidSource { CLIENT, ABSENT, SYNTHESIZED, UNKNOWN, MALFORMED }
enum class RoutingMethod { UUID_HINT, LEGACY_NAME }
enum class AuthenticationMode { PREMIUM, OFFLINE }
enum class ConfirmationRequirement { NONE, BIND_IDENTITY, CONFIRM_OFFLINE_CONNECTION, CONFIRM_LEGACY_ROUTE_OWNER }
enum class LoginPhase { ROUTING, HANDSHAKE, REGISTERING, WAITING_CONFIRMATION, IDENTITY_CONFIRMED, ENDED }
enum class RemoteConnectionState { AWAITING_CONFIRMATION, IDENTITY_CONFIRMED, ENDED }

data class LoginHello(val exactName: String, val clientProtocol: Int, val effectiveProtocol: Int,
                      val uuidSource: UuidSource, val declaredUuid: UUID?)
data class NativeIdentity(val nativeHandle: UUID, val sequence: Long, val mode: AuthenticationMode,
                          val uuid: UUID, val exactName: String)
data class EffectiveIdentity(val uuid: UUID, val exactName: String, val mode: AuthenticationMode)

data class AttemptRequest(val operationId: UUID, val nativeHandle: UUID, val hello: LoginHello)
data class AttemptDecision(val operationId: UUID, val nativeHandle: UUID, val attemptId: String,
                           val exactName: String, val routingMethod: RoutingMethod, val mode: AuthenticationMode,
                           val expectedPremiumUuid: UUID?, val expiresAt: Instant)
data class OutcomeRequest(val operationId: UUID, val attemptId: String, val identity: NativeIdentity)
data class OutcomeReceipt(val operationId: UUID, val attemptId: String, val nativeHandle: UUID, val nativeSequence: Long)
data class RegistrationRequest(val operationId: UUID, val attemptId: String, val original: NativeIdentity,
                               val effective: EffectiveIdentity)
data class RegisteredConnection(val operationId: UUID, val attemptId: String, val nativeHandle: UUID,
                                val connectionId: String, val mode: AuthenticationMode, val effectiveUuid: UUID,
                                val confirmation: ConfirmationRequirement, val stateVersion: Long)
data class ConnectionRead(val operationId: UUID, val connectionId: String)
data class ConnectionState(val operationId: UUID, val connectionId: String, val nativeHandle: UUID,
                           val stateVersion: Long, val state: RemoteConnectionState,
                           val offlineSessionReady: Boolean = false)
data class ChallengeRequest(val operationId: UUID, val connectionId: String, val replaceChallengeId: String?)

/** Secret is short-lived input to presentation only. Never include this value in snapshots/logs. */
class ConfirmationLink(val uri: URI) {
    override fun toString() = "ConfirmationLink([redacted])"
}
class ChallengeOffer(val operationId: UUID, val connectionId: String, val challengeId: String,
                     val purpose: ConfirmationRequirement, val mode: AuthenticationMode, val exactName: String,
                     val expiresAt: Instant, val link: ConfirmationLink?) {
    override fun toString() = "ChallengeOffer(challengeId=$challengeId, link=[redacted])"
}
data class EndConnectionRequest(val operationId: UUID, val connectionId: String, val nativeHandle: UUID, val reason: String)

/** Authentication, persistence and confirmed-connection state belong to the implementation. */
interface LoginBackend {
    fun decideAttempt(request: AttemptRequest): CompletionStage<AttemptDecision>
    fun recordOutcome(request: OutcomeRequest): CompletionStage<OutcomeReceipt>
    fun registerConnection(request: RegistrationRequest): CompletionStage<RegisteredConnection>
    fun issueChallenge(request: ChallengeRequest): CompletionStage<ChallengeOffer>
    fun readConnection(request: ConnectionRead): CompletionStage<ConnectionState>
    fun endConnection(request: EndConnectionRequest): CompletionStage<Unit>
}

fun interface TargetAdmission {
    fun check(request: AdmissionRequest): CompletionStage<AdmissionResult>
}

/** All native checks/effects and permit.claim() execute on this exact physical connection's owner executor. */
interface LoginChannel {
    val nativeHandle: UUID
    val owner: Executor
    /** Atomic, once per physical channel lifetime; never reset on close/coordinator replacement. */
    fun claimLogin(): Boolean
    fun isOwnerThread(): Boolean
    fun isActive(): Boolean
    fun isRegistered(): Boolean
    fun currentBackend(): String?
    fun disconnect(reason: String)
    /** Completes only from this physical channel's close future,not from a queued disconnect. */
    fun physicalClosed(): CompletionStage<Unit>
}

enum class WaitingKind { EXTERNAL, LIMBO }
data class WaitingEnvironment(val kind: WaitingKind, val targetKey: String? = null) {
    init { require((kind == WaitingKind.EXTERNAL) == !targetKey.isNullOrBlank()) }
}
interface LoginWaiting {
    val environment: WaitingEnvironment
    fun enter(channel: LoginChannel): CompletionStage<Unit>
    fun present(channel: LoginChannel, link: ConfirmationLink): CompletionStage<Unit>
}

data class LoginLimits(val serviceTimeout: Duration, val maximumWaiting: Duration, val maximumConnections: Int,
                      val transferTimeout: Duration) {
    init {
        require(!serviceTimeout.isNegative && !serviceTimeout.isZero && serviceTimeout.toMillis() > 0)
        require(!maximumWaiting.isNegative && !maximumWaiting.isZero)
        require(maximumConnections > 0)
        require(!transferTimeout.isNegative && !transferTimeout.isZero && transferTimeout.toMillis() > 0)
    }
}
data class LoginView(val nativeHandle: UUID, val phase: LoginPhase, val attemptId: String?, val connectionId: String?,
                     val confirmation: ConfirmationRequirement?, val stateVersion: Long?, val challengeId: String?,
                     val challengeExpiresAt: Instant?, val challengeNeedsReplacement: Boolean, val activeTargetKey: String?)
data class TransferResult(val disposition: String, val reasonCode: String? = null)

/** Attach the one-shot permit to an already-requested native transfer and observe its settlement. */
fun interface NativeTransferAttempt {
    fun authorize(permit: TransferPermit): CompletionStage<Boolean>
}

/** Single use, exact-target and current-context guard; this does not solve unobserved remote revocation races. */
class TransferPermit internal constructor(private val expectedTarget: String, private val valid: () -> Boolean) {
    private var claimed = false
    internal fun wasClaimed(): Boolean = claimed
    fun claim(actualTarget: String): Boolean {
        if (claimed || actualTarget != expectedTarget || !valid()) return false
        claimed = true
        return true
    }
}

class LoginFailure(val reasonCode: String) : RuntimeException(reasonCode)

enum class EndStatus { LOCAL_ONLY, REGISTRATION_UNCONFIRMED, END_ACKNOWLEDGED, END_UNCONFIRMED }
data class EndObservation(val nativeHandle: UUID, val connectionId: String?, val operationId: UUID, val status: EndStatus)
fun interface EndObserver {
    /** Nonblocking local observation; implementations own any durable end-work/reconciliation outside the coordinator. */
    fun observe(value: EndObservation)
}

internal fun opaque(value: String): Boolean = Regex("[A-Za-z0-9_-]{1,128}").matches(value)
