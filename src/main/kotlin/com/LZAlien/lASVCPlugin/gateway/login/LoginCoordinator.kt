package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.AdmissionRequest
import com.LZAlien.lASVCPlugin.gateway.AdmissionResult
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** New login flow core. Native/waiting/backend ports must be supplied explicitly; no network API is invented here. */
class LoginCoordinator(
    private val backend: LoginBackend,
    private val admission: TargetAdmission,
    private val waiting: LoginWaiting,
    gameplayTargets: Map<String, String>,
    private val confirmationOrigin: URI,
    private val limits: LoginLimits,
    private val clock: Clock,
    private val services: Executor,
    private val ends: EndObserver,
) {
    @Volatile private var targets = gameplayTargets.toMap()
    fun discoverTargets(names: Set<String>) { targets = names.filterNot { it == waiting.environment.targetKey }.associateWith { it } }
    private val lock = Any()
    private val sessions = mutableMapOf<UUID, Session>()
    private val channels = IdentityHashMap<LoginChannel, UUID>()
    private val stopping = AtomicBoolean()
    @Volatile internal var activityRevision = 0L
        private set

    private class Session(val channel: LoginChannel, val hello: LoginHello) {
        val ended = AtomicBoolean()
        val routeOperation = UUID.randomUUID()
        val endOperation = UUID.randomUUID()
        val pending = mutableSetOf<CompletableFuture<*>>()
        val evidenceAccepted = CompletableFuture<Unit>()
        val remotelyEnded = mutableSetOf<String>()
        var phase = LoginPhase.ROUTING
        var decision: AttemptDecision? = null
        var original: NativeIdentity? = null
        var effective: EffectiveIdentity? = null
        var finalized: CompletableFuture<LoginView>? = null
        var registered: RegisteredConnection? = null
        var registrationStarted = false
        var stateVersion = -1L
        var remoteState: RemoteConnectionState? = null
        var waitingEntered = false
        var waitingEntry: CompletableFuture<Unit>? = null
        var waitingDeadline: Instant? = null
        var challengeRequest: ChallengeRequest? = null
        var challengeId: String? = null
        var challengeExpiresAt: Instant? = null
        var challengeNeedsReplacement = false
        var challengeGeneration = 0L
        var transferSequence = 0L
        var authorizationFence = 0L
        val targetFloors = mutableMapOf<String, Long>()
        val nativeTransfers = mutableSetOf<NativeTransfer>()
        var activeTarget: String? = null
        var activeVersion: Long? = null
        var activeBusinessTarget: String? = null
        var activeTransfer: UUID? = null
        var activeArrivalSequence: Long? = null
        val resolvedTargets = mutableMapOf<String, String>()
    }
    private data class NativeTransfer(val version: Long, val permit: TransferPermit, val businessTarget: String, val targetKey: String)

    init {
        require(targets.keys.all { it.isNotBlank() } && targets.values.all(::opaque))
        require(targets.values.toSet().size == targets.size)
        require(waiting.environment.targetKey !in targets.keys)
        require(validOrigin(confirmationOrigin))
    }

    fun begin(channel: LoginChannel, hello: LoginHello): CompletionStage<AttemptDecision> {
        val context = Session(channel, hello)
        synchronized(lock) {
            if (stopping.get()) return failed("PROXY_SHUTDOWN")
            if (channels.containsKey(channel) || sessions.containsKey(channel.nativeHandle)) return failed("DUPLICATE_NATIVE_CONNECTION")
            if (sessions.size >= limits.maximumConnections) return failed("LOGIN_CAPACITY")
            if (!channel.claimLogin()) return failed("NATIVE_CONNECTION_ALREADY_USED")
            sessions[channel.nativeHandle] = context
            channels[channel] = channel.nativeHandle
        }
        return run(context, fatal = true) {
            if (channel.isRegistered()) reject("NATIVE_LOGIN_ALREADY_REGISTERED")
            RoutingRules.validateHello(hello)
            val request = AttemptRequest(context.routeOperation, channel.nativeHandle, hello)
            service(context, action = { backend.decideAttempt(request) }).thenApplyAsync({ decision ->
                active(context)
                if (decision.operationId != request.operationId || decision.nativeHandle != channel.nativeHandle
                    || decision.exactName != hello.exactName || !opaque(decision.attemptId)
                    || decision.routingMethod != expectedMethod(hello)
                    || (decision.routingMethod == RoutingMethod.UUID_HINT && decision.mode == AuthenticationMode.PREMIUM
                        && decision.expectedPremiumUuid != hello.declaredUuid)
                    || (decision.mode == AuthenticationMode.OFFLINE && decision.expectedPremiumUuid != null)) reject("ROUTING_REFERENCE_MISMATCH")
                liveUntil(decision.expiresAt, "ATTEMPT_EXPIRED")
                context.decision = decision
                context.phase = LoginPhase.HANDSHAKE
                decision
            }, channel.owner)
        }
    }

    /** Required native-consumer adapter may await this; it does not wait for Login/Player registration. */
    fun recordNativeIdentity(channel: LoginChannel, identity: NativeIdentity): CompletionStage<Unit> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = true) {
            val decision = context.decision ?: reject("ROUTING_NOT_ESTABLISHED")
            if (context.original != null) {
                if (context.original != identity) reject("NATIVE_EVIDENCE_CONFLICT")
                return@run context.evidenceAccepted
            }
            validateNative(context, identity)
            context.original = identity
            val request = OutcomeRequest(UUID.randomUUID(), decision.attemptId, identity)
            service(context, action = { backend.recordOutcome(request) }).thenApplyAsync({ receipt ->
                active(context)
                liveUntil(decision.expiresAt, "ATTEMPT_EXPIRED")
                if (receipt.operationId != request.operationId || receipt.attemptId != request.attemptId
                    || receipt.nativeHandle != channel.nativeHandle || receipt.nativeSequence != identity.sequence) reject("OUTCOME_RECEIPT_MISMATCH")
                context.evidenceAccepted.complete(Unit)
                Unit
            }, channel.owner)
        }
    }

    /** Final profile may arrive before the outcome HTTP receipt; it waits asynchronously for the independent outcome stage. */
    fun finishIdentity(channel: LoginChannel, effective: EffectiveIdentity): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = true) {
            if (context.effective != null && context.effective != effective) reject("IDENTITY_EVIDENCE_MISMATCH")
            context.effective = effective
            context.finalized?.let { previous ->
                return@run previous.thenApplyAsync({ active(context); view(context) }, channel.owner)
            }
            context.phase = LoginPhase.REGISTERING
            val result = bounded(context, context.evidenceAccepted).thenComposeAsync({
                active(context)
                val original = context.original ?: reject("NATIVE_EVIDENCE_MISSING")
                if (effective.uuid != original.uuid || effective.exactName != original.exactName || effective.mode != original.mode) {
                    reject("IDENTITY_EVIDENCE_MISMATCH")
                }
                val decision = context.decision ?: reject("ROUTING_NOT_ESTABLISHED")
                liveUntil(decision.expiresAt, "ATTEMPT_EXPIRED")
                val request = RegistrationRequest(UUID.randomUUID(), decision.attemptId, original, effective)
                context.registrationStarted = true
                service(context, action = { backend.registerConnection(request) }, late = { reply ->
                    if (registrationMatches(request, reply)) remoteEnd(context, reply.connectionId, "LATE_REGISTRATION")
                }).thenComposeAsync({ reply ->
                    if (!registrationMatches(request, reply)) reject("REGISTRATION_REFERENCE_MISMATCH")
                    if (!valid(context)) {
                        remoteEnd(context, reply.connectionId, "LATE_REGISTRATION")
                        reject("CONNECTION_ENDED")
                    }
                    context.registered = reply
                    context.stateVersion = reply.stateVersion
                    liveUntil(decision.expiresAt, "ATTEMPT_EXPIRED")
                    if (reply.mode == AuthenticationMode.OFFLINE && reply.confirmation !in setOf(
                            ConfirmationRequirement.BIND_IDENTITY, ConfirmationRequirement.CONFIRM_OFFLINE_CONNECTION)) {
                        reject("OFFLINE_CONFIRMATION_REQUIRED")
                    }
                    if (reply.mode == AuthenticationMode.PREMIUM && reply.confirmation == ConfirmationRequirement.CONFIRM_OFFLINE_CONNECTION) {
                        reject("CONFIRMATION_MODE_MISMATCH")
                    }
                    if (reply.confirmation == ConfirmationRequirement.CONFIRM_LEGACY_ROUTE_OWNER
                        && decision.routingMethod != RoutingMethod.LEGACY_NAME) reject("CONFIRMATION_BRANCH_MISMATCH")
                    if (reply.confirmation == ConfirmationRequirement.NONE) {
                        context.phase = LoginPhase.IDENTITY_CONFIRMED
                        context.remoteState = RemoteConnectionState.IDENTITY_CONFIRMED
                        done(view(context))
                    } else {
                        context.phase = LoginPhase.WAITING_CONFIRMATION
                        context.remoteState = RemoteConnectionState.AWAITING_CONFIRMATION
                        done(view(context))
                    }
                }, channel.owner)
            }, channel.owner).toCompletableFuture()
            context.finalized = result
            result
        }
    }

    /** Called only after native formal registration; the adapter supplies actual waiting arrival. */
    fun presentWaiting(channel: LoginChannel): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = true) {
            if (!channel.isRegistered()) reject("NATIVE_LOGIN_NOT_REGISTERED")
            if (context.phase != LoginPhase.WAITING_CONFIRMATION) reject("CONFIRMATION_NOT_PENDING")
            enterWaiting(context).thenComposeAsync({
                if (context.challengeRequest == null) issueChallenge(context, replace = false, retry = false)
                else done(view(context))
            }, channel.owner)
        }
    }

    fun retryChallengeDelivery(channel: LoginChannel): CompletionStage<LoginView> = challengeAction(channel, replace = false)
    fun replaceChallenge(channel: LoginChannel): CompletionStage<LoginView> = challengeAction(channel, replace = true)

    private fun challengeAction(channel: LoginChannel, replace: Boolean): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = false) {
            requireWaiting(context)
            issueChallenge(context, replace, retry = !replace)
        }
    }

    private fun issueChallenge(context: Session, replace: Boolean, retry: Boolean): CompletionStage<LoginView> {
        requireWaiting(context)
        val registered = context.registered ?: reject("CONNECTION_NOT_REGISTERED")
        if (replace && context.challengeId == null) reject("CHALLENGE_METADATA_REQUIRED")
        val request = if (retry) context.challengeRequest ?: reject("CHALLENGE_OPERATION_MISSING") else {
            ChallengeRequest(UUID.randomUUID(), registered.connectionId, if (replace) context.challengeId else null)
                .also { context.challengeRequest = it }
        }
        val generation = ++context.challengeGeneration
        return service(context, action = { backend.issueChallenge(request) }).thenComposeAsync({ offer ->
            active(context)
            if (generation != context.challengeGeneration || context.phase != LoginPhase.WAITING_CONFIRMATION) return@thenComposeAsync done(view(context))
            requireWaiting(context)
            if (offer.operationId != request.operationId || offer.connectionId != registered.connectionId || !opaque(offer.challengeId)
                || offer.purpose != registered.confirmation || offer.mode != registered.mode || offer.exactName != context.original?.exactName) {
                reject("CHALLENGE_REFERENCE_MISMATCH")
            }
            context.challengeId = offer.challengeId
            context.challengeExpiresAt = offer.expiresAt
            context.challengeNeedsReplacement = offer.link == null
            liveUntil(offer.expiresAt, "CHALLENGE_EXPIRED")
            if (offer.link == null) return@thenComposeAsync done(view(context))
            if (!sameOrigin(offer.link.uri, confirmationOrigin)) reject("CHALLENGE_ORIGIN_MISMATCH")
            bounded(context, waiting.present(context.channel, offer.link)).thenApplyAsync({
                active(context)
                view(context)
            }, context.channel.owner)
        }, context.channel.owner).handleAsync({ value, failure ->
            if (failure != null) {
                // Unknown first delivery is not automatically replaced; an explicit retry retains the same operation key.
                active(context)
                if (generation == context.challengeGeneration && context.phase == LoginPhase.WAITING_CONFIRMATION) {
                    context.challengeNeedsReplacement = true
                }
                view(context)
            } else value
        }, context.channel.owner)
    }

    fun refreshConfirmation(channel: LoginChannel): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = false) {
            if (context.phase == LoginPhase.WAITING_CONFIRMATION) requireWaiting(context)
            val registered = context.registered ?: reject("CONNECTION_NOT_REGISTERED")
            val request = ConnectionRead(UUID.randomUUID(), registered.connectionId)
            service(context, action = { backend.readConnection(request) }).thenApplyAsync({ state ->
                active(context)
                if (context.phase == LoginPhase.WAITING_CONFIRMATION) requireWaiting(context)
                if (state.operationId != request.operationId || state.connectionId != registered.connectionId
                    || state.nativeHandle != channel.nativeHandle || state.stateVersion < 0) reject("CONNECTION_REFERENCE_MISMATCH")
                if (state.stateVersion < context.stateVersion) return@thenApplyAsync view(context)
                if (state.stateVersion == context.stateVersion && state.state != context.remoteState) reject("CONNECTION_VERSION_CONFLICT")
                if (state.state == RemoteConnectionState.ENDED) {
                    context.stateVersion = state.stateVersion
                    context.remoteState = state.state
                    terminate(context, "SERVER_CONNECTION_ENDED", notify = false)
                    return@thenApplyAsync view(context)
                }
                if (context.phase == LoginPhase.IDENTITY_CONFIRMED && state.state == RemoteConnectionState.AWAITING_CONFIRMATION) {
                    reject("CONNECTION_STATE_REVERSED")
                }
                context.stateVersion = state.stateVersion
                context.remoteState = state.state
                if (state.state == RemoteConnectionState.IDENTITY_CONFIRMED) {
                    context.phase = LoginPhase.IDENTITY_CONFIRMED
                    context.challengeGeneration++
                    context.challengeId = null
                    context.challengeExpiresAt = null
                    context.challengeNeedsReplacement = false
                }
                view(context)
            }, channel.owner)
        }
    }

    fun admitTarget(channel: LoginChannel, targetKey: String, attempt: NativeTransferAttempt): CompletionStage<TransferResult> {
        val context = find(channel) ?: return done(TransferResult("DENIED", "CONNECTION_ENDED"))
        return run(context, fatal = false) {
            context.transferSequence = Math.incrementExact(context.transferSequence)
            val sequence = context.transferSequence
            val fence = context.authorizationFence
            val targetId = targets[targetKey] ?: return@run done(TransferResult("DENIED", "SERVER_NOT_MANAGED"))
            if (!channel.isRegistered()) return@run done(TransferResult("DENIED", "NATIVE_LOGIN_NOT_REGISTERED"))
            if (context.phase != LoginPhase.IDENTITY_CONFIRMED) return@run done(TransferResult("DENIED", "IDENTITY_CONFIRMATION_REQUIRED"))
            val registered = context.registered ?: reject("CONNECTION_NOT_REGISTERED")
            val transfer = UUID.randomUUID()
            val wire = AdmissionRequest(registered.connectionId, transfer.toString(), sequence, targetId, resolvedTarget = { resolved ->
                CompletableFuture.supplyAsync({
                    active(context)
                    if (!latest(context, sequence, fence)) reject("TRANSFER_SUPERSEDED")
                    context.resolvedTargets[targetKey] = resolved
                    Unit
                }, channel.owner)
            })
            val workflow = service(context, action = { admission.check(wire) }).thenComposeAsync({ decision ->
                active(context)
                if (!latest(context, sequence, fence)) return@thenComposeAsync done(TransferResult("STALE"))
                when (decision) {
                    is AdmissionResult.Denied -> done(TransferResult("DENIED", decision.reasonCode))
                    is AdmissionResult.Unavailable -> done(TransferResult("UNAVAILABLE", decision.reasonCode))
                    is AdmissionResult.Allowed -> {
                        val businessTarget = decision.resolvedServerId ?: targetId
                        context.resolvedTargets[targetKey] = businessTarget
                        val expiry = decision.expiresAt ?: reject("INVALID_ADMISSION")
                        val executionVersion = decision.executionVersion ?: reject("INVALID_ADMISSION")
                        if (executionVersion < 0) reject("INVALID_ADMISSION")
                        if (executionVersion < (context.targetFloors[businessTarget] ?: 0L) || !decision.stillCurrent()) return@thenComposeAsync done(TransferResult("STALE", "EXECUTION_FENCED"))
                        if (decision.decisionId == null || !opaque(decision.decisionId)) reject("INVALID_ADMISSION")
                        liveUntil(expiry, "ADMISSION_EXPIRED")
                        val permit = TransferPermit(targetKey) {
                            channel.isOwnerThread() && valid(context) && channel.isRegistered() && latest(context, sequence, fence)
                                && targetKey in targets && context.phase == LoginPhase.IDENTITY_CONFIRMED && clock.instant().isBefore(expiry)
                                && executionVersion >= (context.targetFloors[businessTarget] ?: 0L) && decision.stillCurrent()
                        }
                        val previousBackend = channel.currentBackend()
                        val work = NativeTransfer(executionVersion, permit, businessTarget, targetKey)
                        context.nativeTransfers.add(work)
                        val native = try { attempt.authorize(permit) } catch (failure: Exception) { context.nativeTransfers.remove(work); throw failure }
                        bounded(context, native, timeout = limits.transferTimeout).handleAsync({ arrived, failure ->
                            context.nativeTransfers.remove(work)
                            if (failure != null) {
                                if (latest(context, sequence, fence)) {
                                    context.authorizationFence = Math.incrementExact(context.authorizationFence)
                                    context.transferSequence = Math.incrementExact(context.transferSequence)
                                }
                                // Native transfer may already have crossed its commit point. Do not re-enter waiting
                                // while an unobserved late backend connection can still arrive on this channel.
                                if (permit.wasClaimed() && valid(context)) terminate(context, "TRANSFER_COMMIT_UNCONFIRMED")
                                return@handleAsync TransferResult("UNCONFIRMED", "TRANSFER_COMMIT_UNCONFIRMED")
                            }
                            val actualBackend = channel.currentBackend()
                            if (valid(context) && ((arrived && (!permit.wasClaimed() || actualBackend != targetKey))
                                    || (actualBackend in targets.keys && actualBackend != previousBackend
                                        && (actualBackend != targetKey || !permit.wasClaimed())))) {
                                terminate(context, "TRANSFER_ADAPTER_VIOLATION")
                                return@handleAsync TransferResult("DENIED", "TRANSFER_ADAPTER_VIOLATION")
                            }
                            if (arrived && valid(context) && channel.currentBackend() == targetKey) {
                                context.activeTarget = targetKey
                                context.activeVersion = executionVersion
                                context.activeBusinessTarget = businessTarget
                                context.activeTransfer = transfer
                                context.activeArrivalSequence = sequence
                                synchronized(lock) { activityRevision++ }
                                context.waitingEntered = false
                                context.waitingEntry = null
                                context.waitingDeadline = null
                            }
                            if (!valid(context) || !latest(context, sequence, fence)) TransferResult("STALE")
                            else if (arrived && channel.currentBackend() == targetKey) TransferResult("CONNECTED")
                            else TransferResult("TRANSFER_FAILED")
                        }, channel.owner)
                    }
                }
            }, channel.owner)
            workflow.handleAsync({ result, failure ->
                if (failure == null) done(result)
                else if (!valid(context) || !latest(context, sequence, fence)) done(TransferResult("STALE"))
                else done(TransferResult("UNCONFIRMED", code(failure)))
            }, channel.owner).thenCompose { it }
        }
    }

    /** Install the durable command's floor on its exact owner before declaring old work settled. */
    fun execute(command: ExecutionCommand): CompletionStage<ExecutionAck> {
        val context = synchronized(lock) { sessions[command.nativeHandle] } ?: return failed("EXECUTION_OWNER_UNKNOWN")
        return run(context, fatal = false) {
            if (context.registered?.connectionId != command.connectionId) reject("EXECUTION_OWNER_MISMATCH")
            val target = command.targetServerId
            val affectedKeys = (targets.filterValues { it == target }.keys + context.resolvedTargets.filterValues { it == target }.keys).toSet()
            if (target != null) context.targetFloors[target] = maxOf(context.targetFloors[target] ?: 0L, command.executionVersion)
            val actual = context.channel.currentBackend()
            val oldClaimed = context.nativeTransfers.any { it.permit.wasClaimed() && (target == null || it.businessTarget == target) && it.version < command.executionVersion }
            val oldActive = actual != null && (actual in affectedKeys || context.activeBusinessTarget == target) && (context.activeTarget != actual || context.activeVersion == null || context.activeVersion!! < command.executionVersion)
            if (command.action == ExecutionAction.END_CONNECTION || affectedKeys.isEmpty() || oldClaimed || oldActive) {
                val physicalClose = context.channel.physicalClosed()
                terminate(context, command.reasonCode, notify = false)
                physicalClose.thenApply { ExecutionAck(command.connectionId, command.nativeHandle, command.executionVersion, "PHYSICAL_CLOSED", null, null, true) }
            } else {
                // An adapter-reported gameplay backend without an independently recorded arrival is unknown.
                if (actual in targets.keys && (context.activeTarget != actual || context.activeVersion == null)) reject("EXECUTION_ACTIVE_TARGET_UNKNOWN")
                done(ExecutionAck(command.connectionId, command.nativeHandle, command.executionVersion, "FENCED",
                    if (actual in targets.keys) context.activeBusinessTarget ?: targets[actual] else null, if (actual in targets.keys) context.activeVersion else null, true))
            }
        }
    }

    /** Native-owner precheck and final recheck surround an asynchronous one-shot server claim. */
    fun scopedEnd(command: ScopedEndCommand, claim: (ScopedEndProof) -> CompletionStage<ScopedEndClaim>): CompletionStage<ScopedEndReceipt> {
        val proof = ScopedEndProof(command.connectionId,command.nativeHandle,command.serverId,command.transferId,
            command.transferSequence.toString(),command.executionVersion.toString())
        val context=synchronized(lock){sessions[command.nativeHandle]}
            ?: return done(ScopedEndReceipt(proof,"UNKNOWN"))
        return run(context,fatal=false){
            val initial=scopedCondition(context,command)
            if(initial!=null)return@run done(ScopedEndReceipt(proof,initial))
            val backend=context.channel.currentBackend();val sequence=context.transferSequence;val fence=context.authorizationFence
            claim(proof).handleAsync({ allowed,failure ->
                if(failure!=null)return@handleAsync done(ScopedEndReceipt(proof,"UNCERTAIN"))
                if(!allowed.allowed || allowed.operationId!=command.operationId)return@handleAsync done(ScopedEndReceipt(proof,"STALE"))
                val until=allowed.expiresAt
                val condition=scopedCondition(context,command)
                if(until==null || !clock.instant().isBefore(until) || !clock.instant().isBefore(command.authorizeUntil)
                    || backend!=context.channel.currentBackend() || sequence!=context.transferSequence || fence!=context.authorizationFence || condition!=null)
                    return@handleAsync done(ScopedEndReceipt(proof,condition?:"STALE"))
                val closed=context.channel.physicalClosed()
                terminate(context,"SCOPED_SERVER_CONNECTION_ENDED",notify=false)
                closed.thenApply{ScopedEndReceipt(proof,"PHYSICAL_CLOSED")}
            },context.channel.owner).thenCompose{it}
        }
    }
    private fun scopedCondition(context:Session,c:ScopedEndCommand):String? {
        if(!valid(context) || context.phase!=LoginPhase.IDENTITY_CONFIRMED || context.registered?.connectionId!=c.connectionId)return "UNKNOWN"
        if(!clock.instant().isBefore(c.authorizeUntil))return "STALE"
        val actual=context.channel.currentBackend() ?: return "UNKNOWN"
        if(context.activeTarget!=actual || context.activeBusinessTarget==null || context.activeTransfer==null || context.activeArrivalSequence==null)return "UNKNOWN"
        if(context.activeBusinessTarget!=c.serverId)return "OTHER"
        if(context.activeTransfer!=c.transferId || context.activeArrivalSequence!=c.transferSequence || context.activeVersion!=c.executionVersion
            || context.transferSequence!=c.transferSequence || context.nativeTransfers.isNotEmpty())return "STALE"
        return null
    }

    /** Trusted invalidation hint prevents an old local decision commit; fresh server checks are still required. */
    fun invalidate(channel: LoginChannel): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = false) {
            context.authorizationFence = Math.incrementExact(context.authorizationFence)
            context.transferSequence = Math.incrementExact(context.transferSequence)
            done(view(context))
        }
    }

    fun snapshot(channel: LoginChannel): CompletionStage<LoginView> {
        val context = find(channel) ?: return failed("CONNECTION_ENDED")
        return run(context, fatal = false) { done(view(context)) }
    }

    /** Only owners may attest current gameplay; an unverified backend invalidates the entire snapshot. */
    internal fun activitySnapshot(): CompletableFuture<ActivitySnapshot> {
        val (revision, tracked) = synchronized(lock) { activityRevision to sessions.values.toList() }
        val observations = tracked.map { context ->
            val observed = CompletableFuture<ActivityArrival?>()
            dispatch(context, observed) {
                val channel = context.channel
                val actual = if (!context.ended.get() && channel.isActive()) channel.currentBackend() else null
                val arrival = if (actual == null) null else {
                    if (context.nativeTransfers.any { it.targetKey == actual && it.permit.wasClaimed() }) {
                        reject("ACTIVITY_ARRIVAL_UNSETTLED")
                    }
                    if (!channel.isRegistered() || context.phase != LoginPhase.IDENTITY_CONFIRMED || actual != context.activeTarget) {
                        reject("ACTIVITY_BACKEND_UNVERIFIED")
                    }
                    ActivityArrival(
                        UUID.fromString(context.registered?.connectionId ?: reject("ACTIVITY_BACKEND_UNVERIFIED")),
                        UUID.fromString(context.activeBusinessTarget ?: reject("ACTIVITY_BACKEND_UNVERIFIED")),
                        context.activeTransfer ?: reject("ACTIVITY_BACKEND_UNVERIFIED"),
                        context.activeArrivalSequence ?: reject("ACTIVITY_BACKEND_UNVERIFIED"),
                    )
                }
                observed.complete(arrival)
            }
            observed
        }
        return CompletableFuture.allOf(*observations.toTypedArray()).thenApply {
            if (stopping.get() || activityRevision != revision) reject("ACTIVITY_SNAPSHOT_SUPERSEDED")
            ActivitySnapshot(revision, observations.mapNotNull { it.join() })
        }
    }

    /** Invoke before stopping native owner executors/transport; a single unknown end does not skip other local closures. */
    fun shutdown(): CompletionStage<List<EndStatus>> {
        val activeChannels = synchronized(lock) {
            stopping.set(true)
            sessions.values.map { it.channel }
        }
        val closures = activeChannels.map { channel ->
            close(channel, "PROXY_SHUTDOWN").handle { value, failure -> if (failure == null) value else EndStatus.END_UNCONFIRMED }
        }
        return CompletableFuture.allOf(*closures.map { it.toCompletableFuture() }.toTypedArray()).thenApply {
            closures.map { it.toCompletableFuture().join() }
        }
    }

    fun close(channel: LoginChannel, reason: String = "NATIVE_CONNECTION_ENDED"): CompletionStage<EndStatus> {
        val context = find(channel) ?: return done(EndStatus.LOCAL_ONLY)
        val result = CompletableFuture<EndStatus>()
        // Immediate fence also protects callbacks already queued on the owner executor.
        context.ended.set(true)
        detach(context)
        dispatch(context, result) {
            val nativeFailure = try { stopLocal(context, reason); null } catch (failure: Exception) { failure }
            val id = context.registered?.connectionId
            if (id == null) {
                val state = if (context.registrationStarted) EndStatus.REGISTRATION_UNCONFIRMED else EndStatus.LOCAL_ONLY
                ends.observe(EndObservation(channel.nativeHandle, null, context.endOperation, state))
                if (nativeFailure == null) result.complete(state) else result.completeExceptionally(nativeFailure)
            } else remoteEnd(context, id, reason).whenComplete { state, failure ->
                if (nativeFailure != null) result.completeExceptionally(nativeFailure)
                else if (failure == null) result.complete(state) else result.completeExceptionally(failure)
            }
        }
        return result
    }

    private fun enterWaiting(context: Session): CompletionStage<Unit> {
        active(context)
        if (!context.channel.isRegistered()) reject("NATIVE_LOGIN_NOT_REGISTERED")
        if (context.waitingEntered) return done(Unit)
        context.waitingEntry?.let { return it }
        if (context.waitingDeadline == null) context.waitingDeadline = clock.instant().plus(limits.maximumWaiting)
        val result = bounded(context, waiting.enter(context.channel), timeout = limits.maximumWaiting).thenApplyAsync({
            active(context)
            if (!clock.instant().isBefore(context.waitingDeadline)) reject("WAITING_EXPIRED")
            context.waitingEntered = true
            Unit
        }, context.channel.owner)
        context.waitingEntry = result
        return result
    }

    private fun requireWaiting(context: Session) {
        active(context)
        if (context.phase != LoginPhase.WAITING_CONFIRMATION) reject("CONFIRMATION_NOT_PENDING")
        val deadline = context.waitingDeadline ?: reject("WAITING_NOT_ENTERED")
        if (!context.waitingEntered) reject("WAITING_NOT_ENTERED")
        if (!clock.instant().isBefore(deadline)) {
            terminate(context, "WAITING_EXPIRED")
            reject("WAITING_EXPIRED")
        }
    }

    private fun registrationMatches(request: RegistrationRequest, reply: RegisteredConnection): Boolean =
        reply.operationId == request.operationId && reply.attemptId == request.attemptId
            && reply.nativeHandle == request.original.nativeHandle && opaque(reply.connectionId)
            && reply.mode == request.effective.mode && reply.effectiveUuid == request.effective.uuid && reply.stateVersion >= 0

    private fun validateNative(context: Session, identity: NativeIdentity) {
        val decision = context.decision ?: reject("ROUTING_NOT_ESTABLISHED")
        liveUntil(decision.expiresAt, "ATTEMPT_EXPIRED")
        if (identity.nativeHandle != context.channel.nativeHandle || identity.sequence < 1 || identity.mode != decision.mode) reject("NATIVE_EVIDENCE_MISMATCH")
        if (identity.mode == AuthenticationMode.OFFLINE) {
            if (identity.exactName != context.hello.exactName || identity.uuid != RoutingRules.offlineUuid(context.hello.exactName)) reject("OFFLINE_IDENTITY_MISMATCH")
        } else if (!identity.exactName.equals(context.hello.exactName, ignoreCase = true)
            || (decision.expectedPremiumUuid != null && identity.uuid != decision.expectedPremiumUuid)) reject("PREMIUM_IDENTITY_MISMATCH")
    }

    private fun view(context: Session) = LoginView(context.channel.nativeHandle, context.phase, context.decision?.attemptId,
        context.registered?.connectionId, context.registered?.confirmation, context.stateVersion.takeIf { it >= 0 },
        context.challengeId, context.challengeExpiresAt, context.challengeNeedsReplacement,
        context.channel.currentBackend()?.takeIf { it in targets.keys })

    private fun expectedMethod(hello: LoginHello) = if (hello.uuidSource == UuidSource.CLIENT) RoutingMethod.UUID_HINT else RoutingMethod.LEGACY_NAME
    private fun latest(context: Session, sequence: Long, fence: Long) = context.transferSequence == sequence && context.authorizationFence == fence
    private fun valid(context: Session): Boolean = !stopping.get() && !context.ended.get() && context.channel.isActive()
        && synchronized(lock) { sessions[context.channel.nativeHandle] === context && channels[context.channel] == context.channel.nativeHandle }
    private fun active(context: Session) { if (!context.channel.isOwnerThread() || !valid(context)) reject("CONNECTION_ENDED") }
    private fun liveUntil(expiry: Instant, reason: String) { if (!clock.instant().isBefore(expiry)) reject(reason) }
    private fun find(channel: LoginChannel): Session? = synchronized(lock) { sessions[channels[channel]]?.takeIf { it.channel === channel } }
    private fun detach(context: Session) = synchronized(lock) {
        if (sessions.remove(context.channel.nativeHandle, context)) activityRevision++
        channels.remove(context.channel)
    }

    private fun stopLocal(context: Session, reason: String) {
        context.phase = LoginPhase.ENDED
        context.challengeGeneration++
        context.challengeId = null
        context.challengeExpiresAt = null
        context.challengeRequest = null
        context.evidenceAccepted.completeExceptionally(LoginFailure(reason))
        context.pending.toList().forEach { it.completeExceptionally(LoginFailure(reason)) }
        if (context.channel.isActive()) context.channel.disconnect(reason)
    }

    private fun terminate(context: Session, reason: String, notify: Boolean = true) {
        if (!context.ended.compareAndSet(false, true)) return
        detach(context)
        try { stopLocal(context, reason) }
        finally { if (notify) context.registered?.connectionId?.let { remoteEnd(context, it, reason) } }
    }

    private fun remoteEnd(context: Session, id: String, reason: String): CompletionStage<EndStatus> {
        if (!context.remotelyEnded.add(id)) return done(EndStatus.END_UNCONFIRMED)
        val result = CompletableFuture<EndStatus>()
        val request = EndConnectionRequest(context.endOperation, id, context.channel.nativeHandle, reason)
        val response = CompletableFuture<Unit>()
        submit(context, response, mayStart = { !response.isDone }) { backend.endConnection(request) }
        response.orTimeout(limits.serviceTimeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete { _, failure ->
            val state = if (failure == null) EndStatus.END_ACKNOWLEDGED else EndStatus.END_UNCONFIRMED
            try {
                ends.observe(EndObservation(context.channel.nativeHandle, id, context.endOperation, state))
                result.complete(state)
            } catch (observationFailure: Exception) { result.completeExceptionally(observationFailure) }
        }
        return result
    }

    /** The timeout covers invocation/queueing too, not only the stage returned by an adapter. */
    private fun <T> service(context: Session, action: () -> CompletionStage<T>, late: (T) -> Unit = {}): CompletableFuture<T> {
        val source = CompletableFuture<T>()
        val result = bounded(context, source, late)
        submit(context, source, mayStart = { !result.isDone && !context.ended.get() && !stopping.get() }, action = action)
        return result
    }

    private fun <T> submit(context: Session, result: CompletableFuture<T>, mayStart: () -> Boolean, action: () -> CompletionStage<T>) {
        try {
            services.execute {
                try {
                    if (!mayStart()) result.completeExceptionally(LoginFailure("SERVICE_OPERATION_ENDED"))
                    else if (context.channel.isOwnerThread()) result.completeExceptionally(LoginFailure("SERVICE_EXECUTOR_ON_NATIVE_OWNER"))
                    else action().whenComplete { value, failure ->
                        if (failure == null) result.complete(value) else result.completeExceptionally(failure)
                    }
                } catch (failure: Exception) { result.completeExceptionally(failure) }
            }
        } catch (failure: Exception) { result.completeExceptionally(failure) }
    }

    private fun <T> bounded(context: Session, source: CompletionStage<T>, late: (T) -> Unit = {}, timeout: java.time.Duration = limits.serviceTimeout): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        context.pending.add(result)
        source.whenComplete { value, failure ->
            if (failure != null) result.completeExceptionally(failure)
            else if (!result.complete(value)) {
                val ignored = CompletableFuture<Unit>()
                dispatch(context, ignored) { late(value); ignored.complete(Unit) }
            }
        }
        result.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
        result.whenComplete { _, _ ->
            val ignored = CompletableFuture<Unit>()
            dispatch(context, ignored) { context.pending.remove(result); ignored.complete(Unit) }
        }
        return result
    }

    private fun <T> run(context: Session, fatal: Boolean, action: () -> CompletionStage<T>): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        dispatch(context, result) {
            try {
                active(context)
                action().whenComplete { value, failure ->
                    dispatch(context, result) {
                        if (failure == null) result.complete(value)
                        else {
                            if (fatal) terminate(context, code(failure))
                            result.completeExceptionally(failure)
                        }
                    }
                }
            } catch (failure: Exception) {
                if (fatal) terminate(context, code(failure))
                result.completeExceptionally(failure)
            }
        }
        return result
    }

    private fun <T> dispatch(context: Session, result: CompletableFuture<T>, action: () -> Unit) {
        try { context.channel.owner.execute { try { action() } catch (failure: Exception) { result.completeExceptionally(failure) } } }
        catch (failure: Exception) { result.completeExceptionally(failure) }
    }

    private fun code(failure: Throwable): String {
        var cause = failure
        while (cause.cause != null && cause !is LoginFailure) cause = cause.cause!!
        return (cause as? LoginFailure)?.reasonCode ?: "GATEWAY_UNAVAILABLE"
    }
    private fun reject(code: String): Nothing = throw LoginFailure(code)
    private fun <T> failed(code: String): CompletableFuture<T> = CompletableFuture.failedFuture(LoginFailure(code))
    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
    private fun validOrigin(uri: URI): Boolean = uri.isAbsolute && uri.host != null && uri.rawUserInfo == null
        && uri.rawQuery == null && uri.rawFragment == null && (uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost", "[::1]")))
    private fun sameOrigin(link: URI, expected: URI): Boolean = link.isAbsolute && link.rawUserInfo == null
        && link.scheme == expected.scheme && link.host.equals(expected.host, ignoreCase = true) && port(link) == port(expected)
    private fun port(uri: URI): Int = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
}
