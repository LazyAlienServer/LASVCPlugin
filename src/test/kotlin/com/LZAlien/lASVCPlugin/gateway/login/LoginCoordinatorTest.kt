package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.AdmissionRequest
import com.LZAlien.lASVCPlugin.gateway.AdmissionResult
import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.sun.net.httpserver.HttpServer
import com.google.gson.JsonParser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.Delayed
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class LoginCoordinatorTest {
    private class TestClock : Clock() {
        @Volatile var now: Instant = Instant.parse("2026-10-26T00:00:00Z")
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneId.of("UTC")
        override fun withZone(zone: ZoneId): Clock = this
    }
    private class Channel(override val nativeHandle: UUID = UUID.randomUUID()) : LoginChannel, AutoCloseable {
        private val ownerThread = AtomicReference<Thread>()
        private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "login-owner-test").also(ownerThread::set) }
        override val owner: Executor = executor
        private val claimed = AtomicBoolean()
        @Volatile var active = true
        @Volatile var registered = false
        @Volatile var backend: String? = null
        val disconnects = CopyOnWriteArrayList<String>()
        val transfers = CopyOnWriteArrayList<String>()
        var transferAction: (String, TransferPermit) -> CompletionStage<Boolean> = { key, permit ->
            assertTrue(isOwnerThread())
            val accepted = permit.claim(key)
            if (accepted) { backend = key; transfers.add(key) }
            ready(accepted)
        }
        var disconnectFailure = false
        var closeSignal = CompletableFuture<Unit>()
        var automaticCloseSignal = true
        override fun physicalClosed(): CompletionStage<Unit> { assertTrue(isOwnerThread()); return closeSignal }
        override fun claimLogin() = claimed.compareAndSet(false, true)
        override fun isOwnerThread() = Thread.currentThread() === ownerThread.get()
        override fun isActive(): Boolean { assertTrue(isOwnerThread()); return active }
        override fun isRegistered(): Boolean { assertTrue(isOwnerThread()); return registered }
        override fun currentBackend(): String? { assertTrue(isOwnerThread()); return backend }
        fun request(core: LoginCoordinator, target: String) = core.admitTarget(this, target) { permit -> transferAction(target, permit) }
        override fun disconnect(reason: String) {
            assertTrue(isOwnerThread()); disconnects.add(reason)
            if (disconnectFailure) throw IllegalStateException("fixture native close failed")
            active = false
            if (automaticCloseSignal) closeSignal.complete(Unit)
        }
        fun barrier() = CompletableFuture.runAsync({}, owner).get(3, TimeUnit.SECONDS)
        override fun close() { executor.shutdownNow(); executor.awaitTermination(3, TimeUnit.SECONDS) }
    }
    private class Waiting : LoginWaiting {
        val entered = CopyOnWriteArrayList<UUID>()
        val links = CopyOnWriteArrayList<ConfirmationLink>()
        var enterFailure = false
        override fun enter(channel: LoginChannel): CompletionStage<Unit> {
            assertTrue(channel.isOwnerThread())
            entered.add(channel.nativeHandle)
            return if (enterFailure) CompletableFuture.failedFuture(IllegalStateException("fixture external waiting unavailable")) else ready(Unit)
        }
        override fun present(channel: LoginChannel, link: ConfirmationLink): CompletionStage<Unit> {
            assertTrue(channel.isOwnerThread()); links.add(link); return ready(Unit)
        }
    }
    private class Backend(private val clock: TestClock) : LoginBackend {
        val attempts = CopyOnWriteArrayList<AttemptRequest>()
        val outcomes = CopyOnWriteArrayList<OutcomeRequest>()
        val registrations = CopyOnWriteArrayList<RegistrationRequest>()
        val challenges = CopyOnWriteArrayList<ChallengeRequest>()
        val endRequests = CopyOnWriteArrayList<EndConnectionRequest>()
        var mode = AuthenticationMode.PREMIUM
        var confirmation = ConfirmationRequirement.NONE
        var routeAction: (AttemptRequest) -> CompletionStage<AttemptDecision> = { request -> ready(route(request)) }
        var outcomeAction: (OutcomeRequest) -> CompletionStage<OutcomeReceipt> = { request -> ready(receipt(request)) }
        var registerAction: (RegistrationRequest) -> CompletionStage<RegisteredConnection> = { request -> ready(registration(request)) }
        var challengeAction: (ChallengeRequest) -> CompletionStage<ChallengeOffer> = { request -> ready(challenge(request)) }
        var readAction: (ConnectionRead) -> CompletionStage<ConnectionState> = { request ->
            ready(ConnectionState(request.operationId, request.connectionId, registrations.last().original.nativeHandle, 2,
                RemoteConnectionState.IDENTITY_CONFIRMED))
        }
        var endAction: (EndConnectionRequest) -> CompletionStage<Unit> = { ready(Unit) }
        fun route(request: AttemptRequest) = AttemptDecision(request.operationId, request.nativeHandle, "fixture-attempt-" + UUID.randomUUID(),
            request.hello.exactName, if (request.hello.uuidSource == UuidSource.CLIENT) RoutingMethod.UUID_HINT else RoutingMethod.LEGACY_NAME,
            mode, if (mode == AuthenticationMode.PREMIUM && request.hello.uuidSource == UuidSource.CLIENT) request.hello.declaredUuid else null,
            clock.now.plusSeconds(60))
        fun receipt(request: OutcomeRequest) = OutcomeReceipt(request.operationId, request.attemptId, request.identity.nativeHandle, request.identity.sequence)
        fun registration(request: RegistrationRequest) = RegisteredConnection(request.operationId, request.attemptId, request.original.nativeHandle,
            "fixture-connection-" + UUID.randomUUID(), request.effective.mode, request.effective.uuid, confirmation, 1)
        fun challenge(request: ChallengeRequest, withSecret: Boolean = true) = ChallengeOffer(request.operationId, request.connectionId,
            "fixture-challenge-" + UUID.randomUUID(), confirmation, mode, registrations.last().original.exactName, clock.now.plusSeconds(300),
            if (withSecret) ConfirmationLink(URI.create("https://laslog.example/confirm?token=fixture-browser-secret")) else null)
        override fun decideAttempt(request: AttemptRequest) = routeAction(request).also { attempts.add(request) }
        override fun recordOutcome(request: OutcomeRequest) = outcomeAction(request).also { outcomes.add(request) }
        override fun registerConnection(request: RegistrationRequest): CompletionStage<RegisteredConnection> {
            registrations.add(request); return registerAction(request)
        }
        override fun issueChallenge(request: ChallengeRequest): CompletionStage<ChallengeOffer> {
            challenges.add(request); return challengeAction(request)
        }
        override fun readConnection(request: ConnectionRead) = readAction(request)
        override fun endConnection(request: EndConnectionRequest): CompletionStage<Unit> { endRequests.add(request); return endAction(request) }
    }

    private val clock = TestClock()
    private val backend = Backend(clock)
    private val waiting = Waiting()
    private val channels = mutableListOf<Channel>()
    private val endObservations = CopyOnWriteArrayList<EndObservation>()
    private val admissionRequests = CopyOnWriteArrayList<AdmissionRequest>()
    private val services = mutableListOf<ExecutorService>()
    private var admissionAction: (AdmissionRequest) -> CompletionStage<AdmissionResult> = { ready(AdmissionResult.Allowed("fixture-decision", clock.now.plusSeconds(10), 0)) }
    private fun core(
        timeout: Duration = Duration.ofSeconds(2),
        max: Int = 8,
        targetAdmission: TargetAdmission? = null,
        transferTimeout: Duration = timeout,
        targets: Map<String, String> = mapOf("game-a" to "managed-a", "game-b" to "managed-b"),
    ): LoginCoordinator {
        val executor = ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(32),
            { task -> Thread(task, "login-service-test") })
        services.add(executor)
        return LoginCoordinator(
        backend, targetAdmission ?: TargetAdmission { request -> admissionRequests.add(request); admissionAction(request) }, waiting,
        targets, URI.create("https://laslog.example"),
        LoginLimits(timeout, Duration.ofMinutes(10), max, transferTimeout), clock, executor, EndObserver(endObservations::add))
    }
    private fun channel(handle: UUID = UUID.randomUUID()) = Channel(handle).also(channels::add)
    private fun hello(mode: AuthenticationMode = backend.mode): LoginHello = if (mode == AuthenticationMode.PREMIUM) {
        LoginHello("Steve", 764, 764, UuidSource.CLIENT, UUID.fromString("00000000-0000-4000-8000-000000000001"))
    } else LoginHello("Steve", 758, 758, UuidSource.ABSENT, null)
    private fun identity(channel: Channel, input: LoginHello) = NativeIdentity(channel.nativeHandle, 1, backend.mode,
        if (backend.mode == AuthenticationMode.OFFLINE) RoutingRules.offlineUuid(input.exactName) else input.declaredUuid!!, input.exactName)
    private fun establish(core: LoginCoordinator, channel: Channel, nativeRegistered: Boolean = true): LoginView {
        val input = hello()
        core.begin(channel, input).await()
        val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        val view = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode)).await()
        channel.registered = nativeRegistered
        return view
    }
    private fun offline() { backend.mode = AuthenticationMode.OFFLINE; backend.confirmation = ConfirmationRequirement.CONFIRM_OFFLINE_CONNECTION }
    @AfterEach fun shutdown() {
        channels.forEach(Channel::close)
        services.forEach { it.shutdownNow(); it.awaitTermination(3, TimeUnit.SECONDS) }
    }

    @Test fun `bound premium goes through server registration and fresh target admission without browser waiting`() {
        val core = core(); val channel = channel()
        val view = establish(core, channel)
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, view.phase)
        assertEquals(backend.registrations.single().attemptId, view.attemptId)
        assertTrue(view.connectionId!!.startsWith("fixture-connection-"))
        assertTrue(waiting.entered.isEmpty()); assertTrue(backend.challenges.isEmpty())
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        assertEquals(view.connectionId, admissionRequests.single().connectionId)
        assertEquals(listOf("game-a"), channel.transfers)
        channel.request(core, "game-b").await()
        assertEquals(listOf(1L, 2L), admissionRequests.map { it.transferSequence })
        assertNotEquals(admissionRequests[0].transferId, admissionRequests[1].transferId)
    }

    @Test fun `offline requires browser confirmation for each new connection then requests direct target admission`() {
        offline(); val core = core(); val channel = channel()
        val pending = establish(core, channel)
        assertEquals(LoginPhase.WAITING_CONFIRMATION, pending.phase)
        assertEquals("IDENTITY_CONFIRMATION_REQUIRED", channel.request(core, "game-a").await().reasonCode)
        assertTrue(admissionRequests.isEmpty())
        assertNull(core.presentWaiting(channel).await().activeTargetKey)
        assertEquals(1, waiting.links.size)
        val confirmed = core.refreshConfirmation(channel).await()
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, confirmed.phase)
        assertEquals(pending.connectionId, confirmed.connectionId)
        assertTrue(admissionRequests.isEmpty())
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        assertEquals(pending.connectionId, admissionRequests.single().connectionId)
        assertEquals("managed-a", admissionRequests.single().targetServerId)
        val other = channel()
        assertEquals(LoginPhase.WAITING_CONFIRMATION, establish(core, other).phase)
        assertEquals("IDENTITY_CONFIRMATION_REQUIRED", other.request(core, "game-a").await().reasonCode)
    }

    @Test fun `unbound premium also waits while offline NONE cannot bypass current-owner confirmation`() {
        backend.confirmation = ConfirmationRequirement.BIND_IDENTITY
        val core = core(); val channel = channel()
        assertEquals(LoginPhase.WAITING_CONFIRMATION, establish(core, channel).phase)
        core.presentWaiting(channel).await()
        assertEquals(1, waiting.links.size)
        offline(); backend.confirmation = ConfirmationRequirement.NONE
        val other = channel()
        assertThrows(Exception::class.java) { establish(core, other) }
        assertFalse(other.active)
    }

    @Test fun `native Login phase never waits for entering Paper before native registration`() {
        offline(); val core = core(); val channel = channel()
        val view = establish(core, channel, nativeRegistered = false)
        assertEquals(LoginPhase.WAITING_CONFIRMATION, view.phase)
        assertTrue(waiting.entered.isEmpty()); assertTrue(backend.challenges.isEmpty())
        assertEquals("NATIVE_LOGIN_NOT_REGISTERED", channel.request(core, "game-a").await().reasonCode)
        channel.registered = true
        core.presentWaiting(channel).await()
        assertEquals(1, waiting.entered.size)
    }

    @Test fun `final Player registration waits for independent native outcome receipt without blocking owner executor`() {
        val held = CompletableFuture<OutcomeReceipt>(); backend.outcomeAction = { held }
        val core = core(); val channel = channel(); val input = hello()
        core.begin(channel, input).await()
        val original = identity(channel, input)
        val finalize = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode))
        val recorded = core.recordNativeIdentity(channel, original)
        channel.barrier()
        assertFalse(finalize.toCompletableFuture().isDone)
        assertTrue(backend.registrations.isEmpty())
        waitUntil { backend.outcomes.size == 1 }
        held.complete(backend.receipt(backend.outcomes.single()))
        recorded.await(); finalize.await()
        assertEquals(1, backend.registrations.size)
    }

    @Test fun `native or effective identity rewrite is rejected before business connection registration`() {
        val core = core(); val channel = channel(); val input = hello()
        core.begin(channel, input).await()
        val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        assertThrows(Exception::class.java) { core.finishIdentity(channel, EffectiveIdentity(UUID.randomUUID(), "Other", original.mode)).await() }
        assertTrue(backend.registrations.isEmpty()); assertFalse(channel.active)
        offline(); val other = channel(); core.begin(other, hello()).await()
        assertThrows(Exception::class.java) { core.recordNativeIdentity(other, NativeIdentity(other.nativeHandle, 1, AuthenticationMode.OFFLINE, UUID.randomUUID(), "Steve")).await() }
        assertFalse(other.active)
    }

    @Test fun `unrecognized UUID source is rejected before routing IO and same physical channel cannot restart`() {
        val core = core(); val channel = channel()
        assertThrows(Exception::class.java) { core.begin(channel, hello().copy(uuidSource = UuidSource.UNKNOWN)).await() }
        assertTrue(backend.attempts.isEmpty())
        channel.active = true
        assertThrows(Exception::class.java) { core.begin(channel, hello()).await() }
        assertTrue(backend.attempts.isEmpty())
    }

    @Test fun `registration response after local close is ended remotely rather than attached to a reconnect`() {
        val held = CompletableFuture<RegisteredConnection>(); backend.registerAction = { held }
        val core = core(); val channel = channel(); val input = hello()
        core.begin(channel, input).await(); val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        val pending = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode))
        waitUntil { backend.registrations.size == 1 }
        assertEquals(EndStatus.REGISTRATION_UNCONFIRMED, core.close(channel).await())
        held.complete(backend.registration(backend.registrations.single()))
        waitUntil { backend.endRequests.size == 1 }
        assertThrows(Exception::class.java) { pending.await() }
        assertTrue(waiting.links.isEmpty()); assertTrue(channel.transfers.isEmpty())
        val next = channel()
        backend.registerAction = { ready(backend.registration(it)) }
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, establish(core, next).phase)
        assertNotEquals(channel.nativeHandle, next.nativeHandle)
        assertEquals(channel.nativeHandle, backend.endRequests.single().nativeHandle)
    }

    @Test fun `expired registration response cleans known connection and timeout cleanup remains explicit`() {
        val held = CompletableFuture<RegisteredConnection>(); backend.registerAction = { held }
        val core = core(); val channel = channel(); val input = hello()
        core.begin(channel, input).await(); val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        val future = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode))
        waitUntil { backend.registrations.size == 1 }
        clock.now = clock.now.plusSeconds(60)
        backend.endAction = { CompletableFuture.failedFuture(IllegalStateException("fixture offline")) }
        held.complete(backend.registration(backend.registrations.single()))
        assertThrows(Exception::class.java) { future.await() }
        waitUntil { endObservations.isNotEmpty() }
        assertEquals(EndStatus.END_UNCONFIRMED, endObservations.last().status)
        assertFalse(channel.active)
    }

    @Test fun `unknown challenge delivery retries original operation then needs explicit replacement without secret replay`() {
        offline(); val core = core(); val channel = channel()
        establish(core, channel)
        backend.challengeAction = { CompletableFuture.failedFuture(IllegalStateException("fixture reply lost")) }
        assertTrue(core.presentWaiting(channel).await().challengeNeedsReplacement)
        assertTrue(waiting.links.isEmpty())
        val originalOperation = backend.challenges.single().operationId
        backend.challengeAction = { ready(backend.challenge(it, withSecret = false)) }
        val metadata = core.retryChallengeDelivery(channel).await()
        assertEquals(originalOperation, backend.challenges.last().operationId)
        assertTrue(metadata.challengeNeedsReplacement); assertTrue(waiting.links.isEmpty())
        backend.challengeAction = { ready(backend.challenge(it)) }
        core.replaceChallenge(channel).await()
        assertNotEquals(originalOperation, backend.challenges.last().operationId)
        assertEquals(metadata.challengeId, backend.challenges.last().replaceChallengeId)
        assertEquals(1, waiting.links.size)
        assertFalse(metadata.toString().contains("fixture-browser-secret"))
        assertFalse(waiting.links.single().toString().contains("fixture-browser-secret"))
    }

    @Test fun `wrong-origin or expired challenge is never shown and configured waiting failure cannot enter game`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        backend.challengeAction = { request -> ready(ChallengeOffer(request.operationId, request.connectionId, "fixture-challenge",
            backend.confirmation, backend.mode, "Steve", clock.now.plusSeconds(300), ConfirmationLink(URI.create("https://foreign.example/secret")))) }
        core.presentWaiting(channel).await()
        assertTrue(waiting.links.isEmpty())
        waiting.enterFailure = true
        val other = channel(); establish(core, other)
        assertThrows(Exception::class.java) { core.presentWaiting(other).await() }
        assertFalse(other.active); assertTrue(other.transfers.isEmpty())
    }

    @Test fun `stale confirmation read cannot undo a newer version and ended response prevents late success`() {
        offline(); val core = core(); val channel = channel(); val registered = establish(core, channel)
        core.presentWaiting(channel).await()
        val older = CompletableFuture<ConnectionState>()
        var olderRequest: ConnectionRead? = null
        backend.readAction = { request -> olderRequest = request; older }
        val first = core.refreshConfirmation(channel)
        waitUntil { olderRequest != null }
        backend.readAction = { request -> ready(ConnectionState(request.operationId, request.connectionId, channel.nativeHandle, 3, RemoteConnectionState.IDENTITY_CONFIRMED)) }
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, core.refreshConfirmation(channel).await().phase)
        older.complete(ConnectionState(olderRequest!!.operationId, registered.connectionId!!, channel.nativeHandle, 2, RemoteConnectionState.AWAITING_CONFIRMATION))
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, first.await().phase)
        backend.readAction = { request -> ready(ConnectionState(request.operationId, request.connectionId, channel.nativeHandle, 4, RemoteConnectionState.ENDED)) }
        assertEquals(LoginPhase.ENDED, core.refreshConfirmation(channel).await().phase)
        assertFalse(channel.active)
        assertEquals("CONNECTION_ENDED", channel.request(core, "game-a").await().reasonCode)
    }

    @Test fun `unavailable B preserves actual A and no automatic gameplay fallback is attempted`() {
        val core = core(); val channel = channel(); establish(core, channel)
        channel.backend = "game-a"
        admissionAction = { ready(AdmissionResult.Unavailable("HTTP_503")) }
        assertEquals("UNAVAILABLE", channel.request(core, "game-b").await().disposition)
        assertEquals("game-a", channel.backend); assertTrue(channel.active)
        assertTrue(waiting.entered.isEmpty()); assertTrue(channel.transfers.isEmpty())
        assertEquals(1, admissionRequests.size)
        assertEquals("SERVER_NOT_MANAGED", channel.request(core, "waiting").await().reasonCode)
        assertEquals(1, admissionRequests.size)
    }

    @Test fun `new transfer supersedes stale HTTP allow and a delayed permit cannot commit after invalidation or target change`() {
        val core = core(); val channel = channel(); establish(core, channel)
        val first = CompletableFuture<AdmissionResult>()
        admissionAction = { request -> if (request.targetServerId == "managed-a") first else ready(AdmissionResult.Allowed("fixture-b", clock.now.plusSeconds(10), 0)) }
        val a = channel.request(core, "game-a")
        waitUntil { admissionRequests.size == 1 }
        assertEquals("CONNECTED", channel.request(core, "game-b").await().disposition)
        first.complete(AdmissionResult.Allowed("fixture-a", clock.now.plusSeconds(10), 0))
        assertEquals("STALE", a.await().disposition)
        assertEquals(listOf("game-b"), channel.transfers)
        var deferred: TransferPermit? = null
        val nativeDone = CompletableFuture<Boolean>()
        channel.transferAction = { _, permit -> deferred = permit; nativeDone }
        val next = channel.request(core, "game-b")
        waitUntil { deferred != null }
        core.invalidate(channel).await()
        val delayedPermit = checkNotNull(deferred)
        val checked = CompletableFuture.supplyAsync({
            assertFalse(delayedPermit.claim("game-a"))
            delayedPermit.claim("game-b")
        }, channel.owner).get(3, TimeUnit.SECONDS)
        assertFalse(checked)
        nativeDone.complete(false)
        assertEquals("STALE", next.await().disposition)
    }

    @Test fun `permit is owner-thread exact-target single-use and expiry checked at actual native commit`() {
        val core = core(); val channel = channel(); establish(core, channel)
        var permit: TransferPermit? = null
        val nativeDone = CompletableFuture<Boolean>()
        channel.transferAction = { _, p -> permit = p; nativeDone }
        val future = channel.request(core, "game-a")
        waitUntil { permit != null }
        val delayedPermit = checkNotNull(permit)
        assertFalse(delayedPermit.claim("game-a")) // Test thread is not the native owner.
        clock.now = clock.now.plusSeconds(10)
        assertFalse(CompletableFuture.supplyAsync({ delayedPermit.claim("game-a") }, channel.owner).get(3, TimeUnit.SECONDS))
        nativeDone.complete(false)
        assertEquals("TRANSFER_FAILED", future.await().disposition)
        admissionAction = { ready(AdmissionResult.Allowed("fixture-new", clock.now.plusSeconds(10), 0)) }
        channel.transferAction = { key, p ->
            assertFalse(p.claim("game-b")); assertTrue(p.claim(key)); assertFalse(p.claim(key))
            channel.backend = key; ready(true)
        }
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
    }

    @Test fun `unknown direct admission reply grants nothing and a fresh target is independently evaluated`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        core.presentWaiting(channel).await(); core.refreshConfirmation(channel).await()
        admissionAction = { ready(AdmissionResult.Unavailable("REQUEST_FAILED")) }
        assertEquals("UNAVAILABLE", channel.request(core, "game-a").await().disposition)
        assertTrue(channel.transfers.isEmpty())
        backend.readAction = { request -> ready(ConnectionState(request.operationId, request.connectionId, channel.nativeHandle,
            3, RemoteConnectionState.IDENTITY_CONFIRMED, offlineSessionReady = true)) }
        core.refreshConfirmation(channel).await()
        admissionAction = { ready(AdmissionResult.Allowed("fixture-b", clock.now.plusSeconds(10), 0)) }
        assertEquals("CONNECTED", channel.request(core, "game-b").await().disposition)
        assertEquals(listOf(1L, 2L), admissionRequests.map { it.transferSequence })
        assertNotEquals(admissionRequests.first().transferId, admissionRequests.last().transferId)
    }

    @Test fun `legacy empty allow is not accepted by new coordinator and service timeout never grants a login`() {
        val core = core(); val channel = channel(); establish(core, channel)
        admissionAction = { ready(AdmissionResult.Allowed()) }
        assertEquals("UNCONFIRMED", channel.request(core, "game-a").await().disposition)
        assertTrue(channel.transfers.isEmpty())
        backend.routeAction = { CompletableFuture() }
        val other = channel()
        assertThrows(Exception::class.java) { core(Duration.ofMillis(60)).begin(other, hello()).await() }
        assertFalse(other.active)
    }

    @Test fun `live session cap is enforced before backend work and actual reconnect is distinct`() {
        val core = core(max = 1); val first = channel(); establish(core, first)
        assertThrows(Exception::class.java) { core.begin(channel(), hello()).await() }
        assertEquals(1, backend.attempts.size)
        core.close(first).await()
        val second = channel(); establish(core, second)
        assertEquals(2, backend.attempts.size)
        assertNotEquals(backend.registrations[0].original.nativeHandle, backend.registrations[1].original.nativeHandle)
    }

    @Test
    fun `runtime HTTP admission uses the server-issued connection before native transfer`() {
        val path = "/api/v1/gateway/connections/$wireConnection/admissions"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(path) { exchange ->
            exchange.use {
                val body = JsonParser.parseString(it.requestBody.readAllBytes().decodeToString()).asJsonObject
                val transfer = body["transferId"].asString
                val response = """
                    {"requestId":"admission","data":{
                        "decision":"ALLOW","decisionId":"$wireDecision","connectionId":"$wireConnection",
                        "transferId":"$transfer","transferSequence":1,"targetServerId":"${wireTargets.getValue("game-a")}",
                        "executionVersion":"0","reasonCode":null,"authorizationRevision":"${"a".repeat(64)}",
                        "issuedAt":"${clock.now}","expiresAt":"${clock.now.plusSeconds(5)}"}}
                """.trimIndent().encodeToByteArray()
                it.responseHeaders.add("Content-Type", "application/json")
                it.sendResponseHeaders(200, response.size.toLong())
                it.responseBody.write(response)
            }
        }
        server.start()
        val transport = GatewayHttpTransport(Duration.ofSeconds(2))
        try {
            val http = wireBackend(server, transport)
            val core = wireCore(http)
            val channel = channel()
            establish(core, channel)
            assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
            assertEquals(listOf("game-a"), channel.transfers)
        } finally {
            transport.shutdown()
            server.stop(0)
        }
    }

    @Test
    fun `activity retries identical heartbeat bytes after an unusable success response`() {
        val core = wireCore()
        val channel = channel()
        establish(core, channel)
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        ActivityHttp(core).use { http ->
            val (session, heartbeat) = http.turn(activitySession(), activityData("{}"))
            assertActivitySession(session)
            assertHeartbeat(heartbeat, generation, initialToken, "1", admissionRequests.single())
            val retry = http.turn(activityAck()).single()
            assertEquals(heartbeat.path, retry.path)
            assertArrayEquals(heartbeat.body, retry.body)
        }
    }

    @Test
    fun `activity conflict renegotiates before sending a heartbeat on the new generation`() {
        val core = wireCore()
        val channel = channel()
        establish(core, channel)
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        val conflict = ActivityReply(409, "{}")
        val newGeneration = "019a0000-0000-7000-8000-000000000011"
        val newToken = "019a0000-0000-7000-8000-000000000012"
        ActivityHttp(core).use { http ->
            val (session, heartbeat) = http.turn(activitySession(), activityData("{}"))
            assertActivitySession(session)
            assertHeartbeat(heartbeat, generation, initialToken, "1", admissionRequests.single())
            val retry = http.turn(conflict).single()
            assertEquals(heartbeat.path, retry.path)
            assertArrayEquals(heartbeat.body, retry.body)
            // The earlier generation may still be fresh. A refused acquisition must not send a heartbeat.
            assertActivitySession(http.turn(conflict).single())
            val (replacement, restarted) = http.turn(activitySession(newGeneration, newToken), activityAck())
            assertActivitySession(replacement)
            assertHeartbeat(restarted, newGeneration, newToken, "1", admissionRequests.single())
        }
    }

    @Test
    fun `activity replaces an unacknowledged snapshot when the player reaches another server`() {
        val core = wireCore()
        val channel = channel()
        establish(core, channel)
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        ActivityHttp(core).use { http ->
            val (session, heartbeat) = http.turn(activitySession(), activityData("{}"))
            assertActivitySession(session)
            assertHeartbeat(heartbeat, generation, initialToken, "1", admissionRequests.single())
            assertEquals("CONNECTED", channel.request(core, "game-b").await().disposition)
            val changed = http.turn(activityAck()).single()
            assertHeartbeat(changed, generation, initialToken, "2", admissionRequests.last())
            core.close(channel).await()
            assertHeartbeat(http.turn(activityAck()).single(), generation, nextToken, "3", null)
        }
    }

    @Test
    fun `activity reports no gameplay while waiting and includes only the actual arrival`() {
        offline()
        val core = wireCore()
        val channel = channel()
        val waiting = establish(core, channel)
        assertEquals(LoginPhase.WAITING_CONFIRMATION, waiting.phase)
        core.presentWaiting(channel).await()
        ActivityHttp(core).use { http ->
            val (session, heartbeat) = http.turn(activitySession(), activityAck())
            assertActivitySession(session)
            assertHeartbeat(heartbeat, generation, initialToken, "1", null)
            core.refreshConfirmation(channel).await()
            assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
            assertHeartbeat(http.turn(activityAck()).single(), generation, nextToken, "2", admissionRequests.single())
        }
    }

    private fun wireCore(http: HttpLoginBackend? = null): LoginCoordinator {
        backend.registerAction = { ready(backend.registration(it).copy(connectionId = wireConnection)) }
        return core(targetAdmission = http, targets = wireTargets)
    }

    private fun wireBackend(server: HttpServer, transport: GatewayHttpTransport) = HttpLoginBackend(
        URI.create("http://127.0.0.1:${server.address.port}/api/v1/gateway/"),
        GatewayServiceCredential(wireCredential),
        transport,
        clock,
    )

    private fun assertActivitySession(request: ActivityRequest) {
        assertEquals("/api/v1/gateway/activity/session", request.path)
        assertEquals("{}", request.body.decodeToString())
    }

    private fun assertHeartbeat(
        request: ActivityRequest,
        generation: String,
        token: String,
        sequence: String,
        arrival: AdmissionRequest?,
    ) {
        val active = if (arrival == null) "[]" else """
            [{"connectionId":"$wireConnection","serverId":"${arrival.targetServerId}",
              "transferId":"${arrival.transferId}","arrivalSequence":"${arrival.transferSequence}"}]
        """.trimIndent()
        val expected = """
            {"generation":"$generation","sequence":"$sequence","freshnessToken":"$token","active":$active}
        """.trimIndent()
        assertEquals("/api/v1/gateway/activity/heartbeat", request.path)
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(request.body.decodeToString()))
    }

    private class ActivityRequest(
        val method: String,
        val path: String,
        val authorization: String?,
        val body: ByteArray,
    )
    private data class ActivityReply(val status: Int, val body: String)

    private fun activityData(data: String) = ActivityReply(200, """{"requestId":"activity","data":$data}""")
    private fun activitySession(generation: String = this.generation, token: String = initialToken) = activityData(
        """{"generation":"$generation","heartbeatSeconds":30,"freshnessToken":"$token"}""",
    )
    private fun activityAck() = activityData("""{"freshnessToken":"$nextToken"}""")

    private class ManualActivityLane : ScheduledThreadPoolExecutor(1) {
        private class Turn(task: Runnable) : FutureTask<Unit>(task, Unit), ScheduledFuture<Unit> {
            override fun getDelay(unit: TimeUnit) = 0L
            override fun compareTo(other: Delayed) = 0
        }

        private val turns = LinkedBlockingQueue<Turn>()
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            Turn(command).also { turns.add(it) }

        fun advance() {
            val next = checkNotNull(turns.poll()) { "No activity turn was scheduled" }
            next.run()
            next.get()
        }
    }

    private inner class ActivityHttp(core: LoginCoordinator) : AutoCloseable {
        private val lane = ManualActivityLane()
        private val replies = LinkedBlockingQueue<ActivityReply>()
        private val requests = LinkedBlockingQueue<ActivityRequest>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val transport = GatewayHttpTransport(Duration.ofSeconds(2))
        private val publisher: ActivityPublisher

        init {
            server.createContext("/") { exchange ->
                exchange.use {
                    requests.add(ActivityRequest(
                        it.requestMethod, it.requestURI.path, it.requestHeaders.getFirst("Authorization"),
                        it.requestBody.readAllBytes(),
                    ))
                    val reply = replies.poll() ?: ActivityReply(500, "{}")
                    val body = reply.body.encodeToByteArray()
                    it.responseHeaders.add("Content-Type", "application/json")
                    it.sendResponseHeaders(reply.status, body.size.toLong())
                    it.responseBody.write(body)
                }
            }
            server.start()
            publisher = ActivityPublisher(core, wireBackend(server, transport), transport, lane)
            publisher.start()
        }

        fun turn(vararg planned: ActivityReply): List<ActivityRequest> {
            replies.addAll(planned.asList())
            lane.advance()
            val sent = ArrayList<ActivityRequest>(planned.size)
            requests.drainTo(sent)
            assertEquals(planned.size, sent.size, "Expected HTTP calls for this publish turn")
            for (request in sent) {
                assertEquals("POST", request.method)
                assertEquals("Bearer $wireCredential", request.authorization)
            }
            return sent
        }

        override fun close() {
            try {
                publisher.close()
            } finally {
                server.stop(0)
            }
        }
    }

    private val wireConnection = "019a0000-0000-7000-8000-000000000001"
    private val wireDecision = "019a0000-0000-7000-8000-000000000002"
    private val wireCredential = "019a0000-0000-7000-8000-000000000003.${"q".repeat(43)}"
    private val wireTargets = mapOf(
        "game-a" to "019a0000-0000-7000-8000-000000000004",
        "game-b" to "019a0000-0000-7000-8000-000000000005",
    )
    private val generation = "019a0000-0000-7000-8000-000000000006"
    private val initialToken = "019a0000-0000-7000-8000-000000000007"
    private val nextToken = "019a0000-0000-7000-8000-000000000008"

    @Test fun `same native result is single flight and contradictory replay cannot rewrite accepted identity`() {
        val core = core(); val channel = channel(); val input = hello()
        core.begin(channel, input).await()
        val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        core.recordNativeIdentity(channel, original).await()
        assertEquals(1, backend.outcomes.size)
        assertThrows(Exception::class.java) { core.recordNativeIdentity(channel, original.copy(sequence = 2)).await() }
        assertEquals(1, backend.outcomes.size)
        assertFalse(channel.active)
    }

    @Test fun `unknown target supersedes an older pending allow instead of reviving the old transfer`() {
        val core = core(); val channel = channel(); establish(core, channel)
        val held = CompletableFuture<AdmissionResult>(); admissionAction = { held }
        val old = channel.request(core, "game-a")
        waitUntil { admissionRequests.size == 1 }
        assertEquals("SERVER_NOT_MANAGED", channel.request(core, "unregistered-name").await().reasonCode)
        held.complete(AdmissionResult.Allowed("fixture-old", clock.now.plusSeconds(10), 0))
        assertEquals("STALE", old.await().disposition)
        assertTrue(channel.transfers.isEmpty())
    }

    @Test fun `later offline target rechecks current access without another browser confirmation`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        core.presentWaiting(channel).await(); core.refreshConfirmation(channel).await()
        channel.request(core, "game-a").await()
        assertEquals("CONNECTED", channel.request(core, "game-b").await().disposition)
        assertEquals(1, waiting.links.size)
        admissionAction = { ready(AdmissionResult.Denied("WHITELIST_REQUIRED")) }
        assertEquals("WHITELIST_REQUIRED", channel.request(core, "game-a").await().reasonCode)
        assertEquals(3, admissionRequests.size)
        assertEquals(listOf("game-a", "game-b"), channel.transfers)
    }

    @Test fun `denial after leaving gameplay never starts or repeats waiting or transfer`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        core.presentWaiting(channel).await(); core.refreshConfirmation(channel).await()
        channel.request(core, "game-a").await()
        channel.backend = null
        admissionAction = { ready(AdmissionResult.Denied("WHITELIST_REQUIRED")) }
        assertEquals("DENIED", channel.request(core, "game-b").await().disposition)
        assertEquals(1, waiting.entered.size)
        assertEquals(1, waiting.links.size)
        assertEquals(listOf("game-a"), channel.transfers)
    }

    @Test fun `known expired challenge metadata permits explicit replacement but never displays expired secret`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        backend.challengeAction = { request -> ready(ChallengeOffer(request.operationId, request.connectionId, "fixture-expired",
            backend.confirmation, backend.mode, "Steve", clock.now,
            ConfirmationLink(URI.create("https://laslog.example/confirm?token=expired-fixture-secret")))) }
        val expired = core.presentWaiting(channel).await()
        assertEquals("fixture-expired", expired.challengeId)
        assertTrue(waiting.links.isEmpty())
        backend.challengeAction = { ready(backend.challenge(it)) }
        core.replaceChallenge(channel).await()
        assertEquals("fixture-expired", backend.challenges.last().replaceChallengeId)
        assertEquals(1, waiting.links.size)
    }

    @Test fun `shutdown closes all exact channels and preserves unknown remote end without permitting new login`() {
        val core = core(); val first = channel(); val second = channel()
        establish(core, first); establish(core, second)
        backend.endAction = { request -> if (request.nativeHandle == first.nativeHandle) ready(Unit)
            else CompletableFuture.failedFuture(IllegalStateException("fixture end response lost")) }
        val ended = core.shutdown().await()
        assertEquals(setOf(EndStatus.END_ACKNOWLEDGED, EndStatus.END_UNCONFIRMED), ended.toSet())
        assertFalse(first.active); assertFalse(second.active)
        assertEquals(2, backend.endRequests.size)
        assertThrows(Exception::class.java) { core.begin(channel(), hello()).await() }
        assertEquals(2, backend.attempts.size)
    }

    @Test fun `late registration after service timeout still emits a known end operation without local revival`() {
        val held = CompletableFuture<RegisteredConnection>(); backend.registerAction = { held }
        val core = core(timeout = Duration.ofMillis(100)); val channel = channel(); val input = hello()
        core.begin(channel, input).await(); val original = identity(channel, input)
        core.recordNativeIdentity(channel, original).await()
        val pending = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode))
        waitUntil { backend.registrations.size == 1 }
        assertThrows(Exception::class.java) { pending.await() }
        assertFalse(channel.active)
        held.complete(backend.registration(backend.registrations.single()))
        waitUntil { backend.endRequests.size == 1 }
        assertTrue(waiting.entered.isEmpty()); assertTrue(channel.transfers.isEmpty())
    }

    @Test fun `old challenge failure cannot overwrite a newer replacement presentation`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        val firstReply = CompletableFuture<ChallengeOffer>()
        backend.challengeAction = { firstReply }
        val old = core.presentWaiting(channel)
        waitUntil { backend.challenges.size == 1 }
        backend.challengeAction = { ready(backend.challenge(it, withSecret = false)) }
        core.retryChallengeDelivery(channel).await()
        backend.challengeAction = { ready(backend.challenge(it)) }
        val fresh = core.replaceChallenge(channel).await()
        assertFalse(fresh.challengeNeedsReplacement)
        firstReply.completeExceptionally(IllegalStateException("fixture original response lost after replacement"))
        assertFalse(old.await().challengeNeedsReplacement)
        assertFalse(core.snapshot(channel).await().challengeNeedsReplacement)
        assertEquals(fresh.challengeId, core.snapshot(channel).await().challengeId)
        assertEquals(1, waiting.links.size)
    }

    @Test fun `confirmation cannot change state without advancing the server version`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        core.presentWaiting(channel).await()
        backend.readAction = { request -> ready(ConnectionState(request.operationId, request.connectionId, channel.nativeHandle,
            1, RemoteConnectionState.IDENTITY_CONFIRMED)) }
        assertThrows(Exception::class.java) { core.refreshConfirmation(channel).await() }
        assertEquals(LoginPhase.WAITING_CONFIRMATION, core.snapshot(channel).await().phase)
        assertEquals("IDENTITY_CONFIRMATION_REQUIRED", channel.request(core, "game-a").await().reasonCode)
    }

    @Test fun `duplicate final profile returns current confirmed view without registering twice`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel)
        core.presentWaiting(channel).await(); core.refreshConfirmation(channel).await()
        val original = backend.registrations.single().original
        val repeated = core.finishIdentity(channel, EffectiveIdentity(original.uuid, original.exactName, original.mode)).await()
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, repeated.phase)
        assertEquals(1, backend.registrations.size)
        assertEquals(1, backend.challenges.size)
    }

    @Test fun `native adapter cannot report a successful move without claiming the exact permit`() {
        val core = core(); val channel = channel(); establish(core, channel)
        channel.transferAction = { key, _ -> channel.backend = key; ready(true) }
        val result = channel.request(core, "game-a").await()
        assertEquals("DENIED", result.disposition)
        assertEquals("TRANSFER_ADAPTER_VIOLATION", result.reasonCode)
        assertFalse(channel.active)
        waitUntil { backend.endRequests.size == 1 }
        assertEquals(1, backend.endRequests.size)
    }

    @Test fun `observed native redirect cannot substitute a different target after permit claim`() {
        val core = core(); val channel = channel(); establish(core, channel)
        channel.transferAction = { key, permit -> assertTrue(permit.claim(key)); channel.backend = "game-b"; ready(true) }
        assertEquals("TRANSFER_ADAPTER_VIOLATION", channel.request(core, "game-a").await().reasonCode)
        assertFalse(channel.active)
        waitUntil { backend.endRequests.size == 1 }
        assertEquals(1, backend.endRequests.size)
    }

    @Test fun `native disconnect failure still attempts known remote end and is not reported as clean close`() {
        val core = core(); val channel = channel(); establish(core, channel)
        channel.disconnectFailure = true
        assertThrows(Exception::class.java) { core.close(channel).await() }
        assertEquals(1, backend.endRequests.size)
        assertEquals("CONNECTION_ENDED", channel.request(core, "game-a").await().reasonCode)
        assertEquals(EndStatus.END_ACKNOWLEDGED, endObservations.last().status)
    }

    @Test fun `exact accepted native replay after attempt expiry does not kick established gameplay or create new receipt`() {
        val core = core(); val channel = channel(); val input = hello()
        establish(core, channel)
        channel.request(core, "game-a").await()
        val original = backend.outcomes.single().identity
        clock.now = clock.now.plusSeconds(61)
        core.recordNativeIdentity(channel, original).await()
        assertTrue(channel.active)
        assertEquals("game-a", channel.backend)
        assertEquals(1, backend.outcomes.size)
        assertEquals(1, backend.registrations.size)
        assertEquals(LoginPhase.IDENTITY_CONFIRMED, core.snapshot(channel).await().phase)
        assertEquals(input.exactName, original.exactName)
    }

    @Test fun `blocking service invocation is isolated from native owner and its late return cannot revive login`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val core = core(timeout = Duration.ofMillis(100)); val channel = channel()
        backend.routeAction = { request ->
            assertFalse(channel.isOwnerThread())
            entered.countDown()
            release.await(2, TimeUnit.SECONDS)
            ready(backend.route(request))
        }
        val pending = core.begin(channel, hello())
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        channel.barrier()
        assertThrows(Exception::class.java) { pending.await() }
        assertFalse(channel.active)
        release.countDown()
        assertEquals("CONNECTION_ENDED", channel.request(core, "game-a").await().reasonCode)
        assertTrue(channel.transfers.isEmpty())
    }

    @Test fun `confirmation polling is single flight bounded and publishes confirmed state once on native owner`() {
        offline(); val core = core(); val channel = channel(); val registered = establish(core, channel)
        core.presentWaiting(channel).await()
        val entered = CountDownLatch(1); val reads = java.util.concurrent.atomic.AtomicInteger()
        val request = AtomicReference<ConnectionRead>(); val held = CompletableFuture<ConnectionState>()
        backend.readAction = { value -> reads.incrementAndGet(); request.set(value); entered.countDown(); held }
        val seen = CopyOnWriteArrayList<LoginView>()
        ConfirmationPoller(core, Duration.ofMillis(5), 1) { current, view -> assertTrue(current.isOwnerThread()); seen.add(view) }.use { poll ->
            assertTrue(poll.track(channel)); assertTrue(poll.track(channel)); assertFalse(poll.track(channel()))
            assertTrue(entered.await(2, TimeUnit.SECONDS)); Thread.sleep(40); assertEquals(1, reads.get())
            held.complete(ConnectionState(request.get().operationId, registered.connectionId!!, channel.nativeHandle, 2, RemoteConnectionState.IDENTITY_CONFIRMED))
            waitUntil { seen.size == 1 }; channel.barrier(); assertEquals(1, seen.size); assertEquals(1, reads.get())
            assertTrue(channel.transfers.isEmpty())
        }
    }

    @Test fun `late confirmation read after physical close never notifies a replacement connection`() {
        offline(); val core = core(); val channel = channel(); val registered = establish(core, channel); core.presentWaiting(channel).await()
        val request = AtomicReference<ConnectionRead>(); val entered = CountDownLatch(1); val held = CompletableFuture<ConnectionState>()
        backend.readAction = { value -> request.set(value); entered.countDown(); held }
        val seen = CopyOnWriteArrayList<LoginView>()
        ConfirmationPoller(core, Duration.ofMillis(5), 1) { _, view -> seen.add(view) }.use { poll ->
            assertTrue(poll.track(channel)); assertTrue(entered.await(2, TimeUnit.SECONDS)); core.close(channel).await()
            val replacement = channel(); establish(core, replacement); core.presentWaiting(replacement).await()
            held.complete(ConnectionState(request.get().operationId, registered.connectionId!!, channel.nativeHandle, 2, RemoteConnectionState.IDENTITY_CONFIRMED))
            channel.barrier(); Thread.sleep(30); assertTrue(seen.isEmpty()); assertEquals(LoginPhase.WAITING_CONFIRMATION, core.snapshot(replacement).await().phase)
        }
    }

    @Test fun `polling preserves waiting during query outage but enforces its finite deadline`() {
        offline(); val core = core(); val channel = channel(); establish(core, channel); core.presentWaiting(channel).await()
        val entered = CountDownLatch(1)
        backend.readAction = { entered.countDown(); CompletableFuture.failedFuture(LoginFailure("SSO_STATE_UNAVAILABLE")) }
        ConfirmationPoller(core, Duration.ofMillis(5), 1) { _, _ -> fail<Unit>("Outage cannot confirm") }.use { poll ->
            assertTrue(poll.track(channel)); assertTrue(entered.await(2, TimeUnit.SECONDS)); assertEquals(LoginPhase.WAITING_CONFIRMATION, core.snapshot(channel).await().phase)
            clock.now = clock.now.plusSeconds(600); waitUntil { !channel.active }; assertEquals(listOf("WAITING_EXPIRED"), channel.disconnects)
            waitUntil { backend.endRequests.isNotEmpty() }
        }
    }

    @Test fun `native transfer completion uses an explicit deadline independent of bounded service IO`() {
        val core = core(timeout = Duration.ofMillis(60), transferTimeout = Duration.ofSeconds(1)); val channel = channel(); establish(core, channel)
        val started = CountDownLatch(1); val arrival = CompletableFuture<Boolean>()
        channel.transferAction = { key, permit -> assertTrue(permit.claim(key)); started.countDown(); arrival }
        val result = channel.request(core, "game-a")
        assertTrue(started.await(2, TimeUnit.SECONDS)); Thread.sleep(100); assertFalse(result.toCompletableFuture().isDone)
        CompletableFuture.runAsync({ channel.backend = "game-a"; arrival.complete(true) }, channel.owner).get(2, TimeUnit.SECONDS)
        assertEquals("CONNECTED", result.await().disposition); assertTrue(channel.active)
    }

    @Test fun `claimed native transfer timeout terminates exact context instead of silently restoring waiting`() {
        val core = core(transferTimeout = Duration.ofMillis(60)); val channel = channel(); establish(core, channel)
        val arrival = CompletableFuture<Boolean>()
        channel.transferAction = { key, permit -> assertTrue(permit.claim(key)); arrival }
        assertEquals("TRANSFER_COMMIT_UNCONFIRMED", channel.request(core, "game-a").await().reasonCode)
        assertFalse(channel.active); assertEquals(listOf("TRANSFER_COMMIT_UNCONFIRMED"), channel.disconnects)
        assertTrue(waiting.entered.isEmpty()); arrival.complete(true)
        assertEquals("CONNECTION_ENDED", channel.request(core, "game-b").await().reasonCode)
    }

    @Test fun `unclaimed native transfer timeout revokes permit so a late callback cannot start a transfer`() {
        val core = core(transferTimeout = Duration.ofMillis(60)); val channel = channel(); establish(core, channel)
        val held = CompletableFuture<Boolean>(); val permit = AtomicReference<TransferPermit>()
        channel.transferAction = { _, value -> permit.set(value); held }
        assertEquals("TRANSFER_COMMIT_UNCONFIRMED", channel.request(core, "game-a").await().reasonCode)
        assertTrue(channel.active)
        val claimed = CompletableFuture.supplyAsync({ permit.get().claim("game-a") }, channel.owner).get(2, TimeUnit.SECONDS)
        assertFalse(claimed); held.complete(false)
        assertTrue(channel.transfers.isEmpty())
    }

    private fun command(view: LoginView, target: String? = "managed-a", version: Long = 1) = ExecutionCommand(UUID.randomUUID(), view.connectionId!!, view.nativeHandle, target, version,
        if (target == null) ExecutionAction.END_CONNECTION else ExecutionAction.FENCE_TARGET, "WHITELIST_ACCESS_ENDED", clock.now)

    @Test fun `durable floor blocks a held old ALLOW and remains after fresh regrant and duplicate command`() {
        val core = core(); val channel = channel(); val view = establish(core, channel)
        val held = CompletableFuture<AdmissionResult>(); admissionAction = { held }
        val pending = channel.request(core, "game-a"); waitUntil { admissionRequests.size == 1 }
        val command = command(view, version = 3); assertEquals("FENCED", core.execute(command).await().outcome)
        assertEquals("FENCED", core.execute(command(view, version = 1)).await().outcome)
        held.complete(AdmissionResult.Allowed("old-decision", clock.now.plusSeconds(10), 0))
        assertEquals("EXECUTION_FENCED", pending.await().reasonCode); assertTrue(channel.transfers.isEmpty()); assertTrue(channel.active)
        admissionAction = { ready(AdmissionResult.Allowed("fresh-decision", clock.now.plusSeconds(10), 3)) }
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        assertEquals("FENCED", core.execute(command).await().outcome); assertTrue(channel.active)
        admissionAction = { ready(AdmissionResult.Allowed("obsolete-decision", clock.now.plusSeconds(10), 2)) }
        assertEquals("EXECUTION_FENCED", channel.request(core, "game-a").await().reasonCode); assertEquals(listOf("game-a"), channel.transfers)
    }
    @Test fun `durable floor revokes an unclaimed native permit before FENCED acknowledgment`() {
        val core = core(); val channel = channel(); val view = establish(core, channel); val permit = AtomicReference<TransferPermit>(); val native = CompletableFuture<Boolean>()
        channel.transferAction = { _, value -> permit.set(value); native }; val pending = channel.request(core, "game-a"); waitUntil { permit.get() != null }
        assertEquals("FENCED", core.execute(command(view)).await().outcome)
        assertFalse(CompletableFuture.supplyAsync({ permit.get().claim("game-a") }, channel.owner).get())
        native.complete(false); pending.await(); assertTrue(channel.active); assertTrue(channel.transfers.isEmpty())
    }
    @Test fun `discovered endpoint binding version is checked again at native permit claim`() {
        val core = core(); val channel = channel(); establish(core, channel);core.discoverTargets(setOf("game-a", "game-b"))
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        admissionAction = { ready(AdmissionResult.Allowed("endpoint-decision", clock.now.plusSeconds(10), 0, "managed-a", { current.get() })) }
        val permit = AtomicReference<TransferPermit>();val native = CompletableFuture<Boolean>()
        channel.transferAction = { _, value -> permit.set(value);native }
        val pending = channel.request(core, "game-a");waitUntil { permit.get() != null }
        current.set(false)
        assertFalse(CompletableFuture.supplyAsync({ permit.get().claim("game-a") }, channel.owner).get())
        native.complete(false);pending.await();assertTrue(channel.transfers.isEmpty());assertTrue(channel.active)
    }
    @Test fun `held discovered B reduction preserves independently established A and fences the late reply`() {
        val core = core(); val channel = channel();val view = establish(core, channel);core.discoverTargets(setOf("game-a", "game-b"))
        admissionAction = { request -> request.resolvedTarget("managed-a").thenApply { AdmissionResult.Allowed("a", clock.now.plusSeconds(10), 0, "managed-a") } }
        assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        val held = CompletableFuture<AdmissionResult>();val resolved = CompletableFuture<Unit>()
        admissionAction = { request -> request.resolvedTarget("managed-b").thenCompose { resolved.complete(Unit);held } }
        val pending = channel.request(core, "game-b");resolved.await()
        val receipt = core.execute(command(view, "managed-b")).await()
        assertEquals("FENCED", receipt.outcome);assertEquals("managed-a", receipt.activeTargetServerId);assertTrue(channel.active)
        held.complete(AdmissionResult.Allowed("old-b", clock.now.plusSeconds(10), 0, "managed-b"))
        assertEquals("EXECUTION_FENCED", pending.await().reasonCode);assertEquals(listOf("game-a"), channel.transfers);assertTrue(channel.active)
    }
    @Test fun `active reduction requires actual physical close future and cannot acknowledge a queued disconnect`() {
        val core = core(); val channel = channel(); val view = establish(core, channel); channel.request(core, "game-a").await(); channel.automaticCloseSignal = false
        val receipt = core.execute(command(view)); channel.barrier(); assertFalse(channel.active); assertFalse(receipt.toCompletableFuture().isDone)
        channel.closeSignal.complete(Unit); assertEquals("PHYSICAL_CLOSED", receipt.await().outcome)
        assertThrows(Exception::class.java) { core.execute(command(view)).await() }
    }
    @Test fun `claimed superseded old transfer is settled by closing even while another healthy target is active`() {
        val core = core(); val channel = channel(); val view = establish(core, channel); val claimed = CountDownLatch(1); val old = CompletableFuture<Boolean>()
        channel.transferAction = { key, permit -> assertTrue(permit.claim(key)); if (key == "game-b") { claimed.countDown(); old } else { channel.backend = key; ready(true) } }
        val first = channel.request(core, "game-b"); assertTrue(claimed.await(2, TimeUnit.SECONDS)); assertEquals("CONNECTED", channel.request(core, "game-a").await().disposition)
        assertEquals("PHYSICAL_CLOSED", core.execute(command(view, "managed-b")).await().outcome); old.complete(true); first.await(); assertFalse(channel.active)
    }
    @Test fun `unrelated target fence preserves independently known active target and exact other owner`() {
        val core = core(); val channel = channel(); val view = establish(core, channel); channel.request(core, "game-a").await()
        val other = channel(); establish(core, other)
        val receipt = core.execute(command(view, "managed-b")).await(); assertEquals("FENCED", receipt.outcome); assertEquals("managed-a", receipt.activeTargetServerId); assertEquals(0L, receipt.activeExecutionVersion)
        assertTrue(channel.active); assertTrue(other.active)
        val wrong = command(view).copy(connectionId = "different-owner"); assertThrows(Exception::class.java) { core.execute(wrong).await() }; assertTrue(channel.active)
        assertEquals("PHYSICAL_CLOSED", core.execute(command(view, null, 2)).await().outcome); assertTrue(other.active)
    }
    @Test fun `execution worker replays a cached receipt after lost ACK even when command disappears from polling`() {
        val core = core(); val channel = channel(); val view = establish(core, channel); val command = command(view)
        val polls = java.util.concurrent.atomic.AtomicInteger(); val acks = CopyOnWriteArrayList<ExecutionAck>()
        val backend = object : GatewayExecutionBackend {
            override fun pollExecution(wait: Duration, limit: Int): CompletionStage<List<ExecutionCommand>> { assertFalse(channel.isOwnerThread()); return ready(if (polls.incrementAndGet() == 1) listOf(command) else emptyList()) }
            override fun acknowledgeExecution(command: ExecutionCommand, ack: ExecutionAck): CompletionStage<Unit> { assertFalse(channel.isOwnerThread()); acks.add(ack); return if (acks.size == 1) CompletableFuture.failedFuture(LoginFailure("GATEWAY_BACKEND_UNAVAILABLE")) else ready(Unit) }
        }
        GatewayExecutionPoller(backend, core, Duration.ZERO, Duration.ofMillis(10), Duration.ofSeconds(1), 2).use {
            waitUntil { acks.size >= 2 }; assertEquals(acks[0], acks[1]); assertEquals("FENCED", acks[0].outcome); assertTrue(channel.active)
        }
    }

    @Test fun scopedEndCanonicalAbsenceReleasesOnlyItsPendingSlot() {
        val serverId = UUID.randomUUID().toString()
        backend.registerAction = { ready(backend.registration(it).copy(connectionId = UUID.randomUUID().toString())) }
        admissionAction = { ready(AdmissionResult.Allowed("scoped-test", clock.now.plusSeconds(10), 0, serverId)) }
        val core = core()
        fun arrivedCommand(): Pair<Channel, String> {
            val owner = channel()
            establish(core, owner)
            assertEquals("CONNECTED", owner.request(core, "game-a").await().disposition)
            val admission = admissionRequests.last()
            return owner to """{"operationId":"${UUID.randomUUID()}","connectionId":"${admission.connectionId}","nativeHandle":"${owner.nativeHandle}","serverId":"$serverId","transferId":"${admission.transferId}","transferSequence":"${admission.transferSequence}","executionVersion":"0","authorizeUntil":"${clock.now.plusSeconds(10)}"}"""
        }
        val (oldOwner, oldCommand) = arrivedCommand()
        val (freshOwner, freshCommand) = arrivedCommand()
        val old = JsonParser.parseString(oldCommand).asJsonObject["operationId"].asString
        val fresh = JsonParser.parseString(freshCommand).asJsonObject["operationId"].asString
        val path = "/api/v1/gateway/scoped-end-commands"
        val token = "${UUID.randomUUID()}.${"q".repeat(43)}"
        fun data(value: String) = """{"requestId":"fixture","data":$value}"""
        fun commands(row: String) = data("""{"commands":[$row]}""")
        fun error(code: String = "RESOURCE_NOT_FOUND", requestId: String = "fixture", message: String = "The resource is unavailable.") =
            """{"requestId":"$requestId","error":{"code":"$code","message":"$message"}}"""
        data class Reply(val status: Int, val body: String, val mediaType: String = "application/json")
        data class Request(val method: String, val uri: URI, val auth: String?, val reply: CompletableFuture<Reply>)
        val requests = LinkedBlockingQueue<Request>()
        val replies = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val transport = GatewayHttpTransport(Duration.ofSeconds(1))
        fun expect(method: String, route: String, after: String): CompletableFuture<Reply> {
            val request = requests.poll(4, TimeUnit.SECONDS) ?: fail<Request>("$after: no $method $route")
            assertEquals(method to route, request.method to request.uri.toString(), after)
            assertEquals("Bearer $token", request.auth)
            return request.reply
        }
        server.executor = replies
        server.createContext(path) { exchange ->
            exchange.use {
                it.requestBody.readAllBytes()
                val request = Request(it.requestMethod, it.requestURI, it.requestHeaders.getFirst("Authorization"), CompletableFuture())
                requests.add(request)
                val reply = request.reply.get(8, TimeUnit.SECONDS)
                it.responseHeaders.add("Content-Type", reply.mediaType)
                val bytes = reply.body.toByteArray()
                it.sendResponseHeaders(reply.status, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val http = HttpLoginBackend(URI.create("http://127.0.0.1:${server.address.port}/api/v1/gateway/"), GatewayServiceCredential(token), transport, clock)
            ScopedEndPoller(http, core, Duration.ofMillis(10), Duration.ofSeconds(3), 1).use {
                expect("GET", "$path?limit=1", "initial poll").complete(Reply(200, commands(oldCommand)))
                expect("POST", "$path/$old/claim", "issued command").complete(Reply(503, error("AUTHORIZATION_STATE_UNAVAILABLE")))
                var read = expect("GET", "$path/$old", "claim reply unavailable")
                for ((name, response) in listOf(
                    "invalid JSON" to Reply(404, "{"),
                    "wrong code" to Reply(404, error("STATE_CONFLICT")),
                    "missing message" to Reply(404, """{"requestId":"fixture","error":{"code":"RESOURCE_NOT_FOUND"}}"""),
                    "blank message" to Reply(404, error(message = " ")),
                    "blank request ID" to Reply(404, error(requestId = "")),
                    "wrong media type" to Reply(404, error(), "text/html"),
                    "media type prefix" to Reply(404, error(), "application/json-impostor"),
                    "conflicting success data" to Reply(404, error().dropLast(1) + ""","data":{"operationRef":"$fresh","state":"EXECUTED"}}"""),
                    "non-404 same error code" to Reply(410, error()),
                    "unauthorized" to Reply(401, error("AUTHENTICATION_REQUIRED")),
                    "wrong operation" to Reply(200, data("""{"operationRef":"$fresh","state":"EXECUTED"}""")),
                    "5xx" to Reply(503, error("AUTHORIZATION_STATE_UNAVAILABLE")),
                )) {
                    read.complete(response)
                    read = expect("GET", "$path/$old", name)
                }
                val held = read
                read = expect("GET", "$path/$old", "real HTTP timeout with no response")
                held.complete(Reply(404, error()))
                read.complete(Reply(404, error(), "Application/JSON; charset=utf-8"))
                expect("GET", "$path?limit=1", "matching canonical 404 must free the saturated lane")
                    .complete(Reply(200, commands(oldCommand)))
                expect("GET", "$path?limit=1", "stale same-tick poll must not re-claim absent command")
                    .complete(Reply(200, commands(freshCommand)))
                expect("POST", "$path/$fresh/claim", "fresh independent arrival must be claimed once")
                    .complete(Reply(200, data("""{"operationId":"$fresh","allowed":false,"expiresAt":null}""")))
                expect("GET", "$path/$fresh", "fresh command reconciliation")
                    .complete(Reply(200, data("""{"operationRef":"$fresh","state":"NO_ACTION"}""")))
                expect("GET", "$path?limit=1", "fresh command must settle without repeat claim or receipt")
                    .complete(Reply(200, commands("")))
                assertTrue(oldOwner.active && freshOwner.active)
                assertTrue(oldOwner.disconnects.isEmpty() && freshOwner.disconnects.isEmpty())
            }
        } finally {
            transport.shutdown(); server.stop(0); replies.shutdownNow()
        }
    }

    companion object {
        private fun <T> ready(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
        private fun <T> CompletionStage<T>.await(): T = toCompletableFuture().get(3, TimeUnit.SECONDS)
        private fun waitUntil(predicate: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!predicate()) {
                if (System.nanoTime() >= deadline) fail<Unit>("Asynchronous coordinator condition missing")
                Thread.sleep(2)
            }
        }
    }
}
