// W08-P explicit in-process service fixture + original LimboAPI presentation. No real LASLOG/SSO authority.
package com.las.w08login;

import com.LZAlien.lASVCPlugin.gateway.AdmissionResult;
import com.LZAlien.lASVCPlugin.gateway.login.*;
import com.LZAlien.lASVCPlugin.w08login.NativeLoginAdapter;
import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.proxy.*;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import net.elytrium.limboapi.api.*;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.player.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.slf4j.Logger;

public final class LoginFlowFixture {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Gson gson = new Gson();
    private final String mode = System.getProperty("las.w08.login.mode");
    private final Path control = Path.of(System.getProperty("las.w08.login.control"));
    private final ThreadPoolExecutor services = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(32), Thread.ofPlatform().name("w08-p-service-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    private final List<ScheduledTask> tasks = new CopyOnWriteArrayList<>();
    private final Map<String, RegistrationRequest> registrations = new ConcurrentHashMap<>();
    private final Set<String> requested = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean probed = new AtomicBoolean();
    private final AtomicInteger registrationGates = new AtomicInteger();
    private LoginCoordinator core;
    private NativeLoginAdapter adapter;
    private Limbo waiting;

    @Inject public LoginFlowFixture(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.login.fixture") || !control.isAbsolute() || !Files.isDirectory(control))
            throw new IllegalStateException("W08-P fixture only");
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        LimboFactory factory = (LimboFactory) proxy.getPluginManager().getPlugin("limboapi").orElseThrow().getInstance().orElseThrow();
        waiting = factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END, 0, 64, 0, 0, 0))
            .setName("W08-P new login waiting").setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2).setReadTimeout(10000);
        Backend backend=new Backend();
        core = new LoginCoordinator(backend, request -> {
            emit("ADMISSION_REQUEST", Map.of("connectionId", request.getConnectionId(), "target", request.getTargetServerId(),"sequence",request.getTransferSequence()));
            emit("ADMISSION_DENIED", Map.of("connectionId", request.getConnectionId(), "target", request.getTargetServerId()));
            return CompletableFuture.completedFuture(new AdmissionResult.Denied("FIXTURE_NO_WHITELIST"));
        }, new Waiting(), Map.of("game", "fixture-game"), URI.create("https://confirmation.invalid"),
            new LoginLimits(Duration.ofMillis(1500), Duration.ofSeconds(30), 16,Duration.ofMillis(1500)), Clock.systemUTC(), services,
            end -> emit("END_OBSERVED", Map.of("handle", end.getNativeHandle().toString(), "status", end.getStatus().name())));
        adapter = new NativeLoginAdapter(proxy, core, loginEvent -> {
            int protocol = loginEvent.getConnection().getProtocolVersion().getProtocol();
            // These runs have only the exact direct wire client and no protocol translator.
            if (protocol != 758 && protocol != 760 && protocol != 764) throw new LoginFailure("UNVERIFIED_PROTOCOL_PROVENANCE");
            return new LoginHello(loginEvent.getUsername(), protocol, protocol,
                loginEvent.getUniqueId() == null ? UuidSource.ABSENT : UuidSource.CLIENT, loginEvent.getUniqueId());
        }, this::emit, 16,backend,services,Duration.ofMillis(1500));
        adapter.register(this);
        emit("INVENTORY", Map.of("plugins", proxy.getPluginManager().getPlugins().stream().map(p -> p.getDescription().getId()).sorted().toList()));
        tasks.add(proxy.getScheduler().buildTask(this, () -> {
            if (Files.isRegularFile(control.resolve("probe-owner")) && probed.compareAndSet(false, true)) adapter.probeOwners();
            if (!Files.isRegularFile(control.resolve("confirm"))) return;
            for (var player : proxy.getAllPlayers()) {
                var channel = adapter.find(player);
                if (channel == null || !requested.add(channel.getNativeHandle().toString())) continue;
                core.refreshConfirmation(channel).thenCompose(view -> core.admitTarget(channel, "game", permit -> {
                    throw new IllegalStateException("Denied fixture must never receive a permit");
                })).whenComplete((result, failure) ->
                    emit("CONFIRMED_TARGET_RESULT", Map.of("handle", channel.getNativeHandle().toString(),
                        "disposition", failure == null ? result.getDisposition() : "UNCONFIRMED")));
            }
        }).repeat(Duration.ofMillis(20)).schedule());
    }

    @Subscribe(priority = Short.MAX_VALUE) public void rejectBeforeAdapter(PreLoginEvent event) {
        if (!event.getUsername().matches("W08P[A-Za-z0-9]{1,12}") || mode.equals("pre-denied")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W08-P explicit denial")));
            emit("PRIOR_DENIAL", Map.of("name", event.getUsername()));
        }
    }

    @Subscribe public void registered(PostLoginEvent event) {
        var channel = adapter.find(event.getPlayer());
        if (channel == null) return;
        channel.getOwner().execute(() -> {
            emit("POST_REGISTERED", Map.of("handle", channel.getNativeHandle().toString(), "registered", channel.isRegistered()));
            core.presentWaiting(channel).whenComplete((view, failure) ->
                emit("WAITING_READY", Map.of("handle", channel.getNativeHandle().toString(), "success", failure == null)));
        });
    }

    @Subscribe public void tamper(GameProfileRequestEvent event) {
        if (mode.equals("tamper")) {
            event.setGameProfile(event.getGameProfile().withId(UUID.fromString("01234567-89ab-cdef-0123-456789abcdef")));
            emit("PROFILE_TAMPERED", Map.of("handle", event.getConnection().w08NativeSnapshot().handle().toString()));
        }
    }

    private final class Backend implements LoginBackend,NativeConnectionLifecycle {
        private void service(String kind, UUID handle) {
            if (!Thread.currentThread().getName().startsWith("w08-p-service-")) throw new IllegalStateException("Service invoked on native/event thread");
            emit(kind, Map.of("handle", handle.toString(), "serviceThread", true));
        }
        @Override public CompletionStage<AttemptDecision> decideAttempt(AttemptRequest request) {
            service("ATTEMPT_REQUEST", request.getNativeHandle());
            emit("ATTEMPT_INPUT", Map.of("handle", request.getNativeHandle().toString(), "source", request.getHello().getUuidSource().name(),
                "declaredUuidPresent", request.getHello().getDeclaredUuid() != null, "protocol", request.getHello().getClientProtocol()));
            AuthenticationMode selected = mode.equals("pending-close") ? AuthenticationMode.PREMIUM : AuthenticationMode.OFFLINE;
            var decision = new AttemptDecision(request.getOperationId(), request.getNativeHandle(), "fixture-attempt-" + UUID.randomUUID(),
                request.getHello().getExactName(), request.getHello().getUuidSource() == UuidSource.CLIENT ? RoutingMethod.UUID_HINT : RoutingMethod.LEGACY_NAME,
                selected, selected == AuthenticationMode.PREMIUM ? request.getHello().getDeclaredUuid() : null, Instant.now().plusSeconds(20));
            return gate("route", decision, request.getNativeHandle());
        }
        @Override public CompletionStage<OutcomeReceipt> recordOutcome(OutcomeRequest request) {
            service("OUTCOME_REQUEST", request.getIdentity().getNativeHandle());
            return gate("outcome", new OutcomeReceipt(request.getOperationId(), request.getAttemptId(),
                request.getIdentity().getNativeHandle(), request.getIdentity().getSequence()), request.getIdentity().getNativeHandle());
        }
        @Override public CompletionStage<RegisteredConnection> registerConnection(RegistrationRequest request) {
            service("REGISTRATION_REQUEST", request.getOriginal().getNativeHandle());
            String id = "fixture-connection-" + UUID.randomUUID();
            registrations.put(id, request);
            return gate("registration", new RegisteredConnection(request.getOperationId(), request.getAttemptId(), request.getOriginal().getNativeHandle(), id,
                request.getEffective().getMode(), request.getEffective().getUuid(), ConfirmationRequirement.CONFIRM_OFFLINE_CONNECTION, 1), request.getOriginal().getNativeHandle());
        }
        @Override public CompletionStage<ChallengeOffer> issueChallenge(ChallengeRequest request) {
            var registration = registrations.get(request.getConnectionId());
            service("CHALLENGE_REQUEST", registration.getOriginal().getNativeHandle());
            return CompletableFuture.completedFuture(new ChallengeOffer(request.getOperationId(), request.getConnectionId(), "fixture-challenge-" + UUID.randomUUID(),
                ConfirmationRequirement.CONFIRM_OFFLINE_CONNECTION, registration.getEffective().getMode(), registration.getEffective().getExactName(),
                Instant.now().plusSeconds(20), new ConfirmationLink(URI.create("https://confirmation.invalid/fixture/secret-not-logged"))));
        }
        @Override public CompletionStage<ConnectionState> readConnection(ConnectionRead request) {
            var registration = registrations.get(request.getConnectionId());
            service("CONFIRMATION_READ", registration.getOriginal().getNativeHandle());
            boolean confirmed = Files.isRegularFile(control.resolve("confirm"));
            return CompletableFuture.completedFuture(new ConnectionState(request.getOperationId(), request.getConnectionId(), registration.getOriginal().getNativeHandle(),
                confirmed ? 2 : 1, confirmed ? RemoteConnectionState.IDENTITY_CONFIRMED : RemoteConnectionState.AWAITING_CONFIRMATION, confirmed));
        }
        @Override public CompletionStage<Unit> endConnection(EndConnectionRequest request) {
            service("REMOTE_END", request.getNativeHandle());
            emit("REMOTE_END_REFERENCE", Map.of("handle", request.getNativeHandle().toString(), "connectionId", request.getConnectionId(),
                "operationId", request.getOperationId().toString(), "reason", request.getReason()));
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
        @Override public CompletionStage<Unit> endNativeConnection(NativeConnectionEnd request) {
            service("FIXTURE_NATIVE_END",request.getNativeHandle());
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
    }

    private <T> CompletionStage<T> gate(String stage, T reply, UUID handle) {
        boolean reconnectGate = mode.equals("reconnect") && stage.equals("registration") && registrationGates.getAndIncrement() == 0;
        if (!mode.equals(stage + "-gate") && !mode.equals("close-" + stage)
            && !(mode.equals("twins") && stage.equals("route")) && !(mode.equals("outcome-timeout") && stage.equals("outcome")) && !reconnectGate)
        {
            if (stage.equals("outcome")) emit("OUTCOME_PORT_RETURN", Map.of("handle", handle.toString()));
            return CompletableFuture.completedFuture(reply);
        }
        var done = new CompletableFuture<T>();
        var completed = new AtomicBoolean();
        var task = new AtomicReference<ScheduledTask>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        task.set(proxy.getScheduler().buildTask(this, () -> {
            if (!Files.isRegularFile(control.resolve("release-" + stage)) && System.nanoTime() < deadline) return;
            if (!completed.compareAndSet(false, true)) return;
            if (Files.isRegularFile(control.resolve("release-" + stage))) {
                emit("GATE_RETURN", Map.of("stage", stage, "handle", handle.toString()));
                if (stage.equals("outcome")) emit("OUTCOME_PORT_RETURN", Map.of("handle", handle.toString()));
                done.complete(reply);
            } else {
                emit("GATE_DEADLINE", Map.of("stage", stage));
                done.completeExceptionally(new IllegalStateException("Explicit fixture gate expired"));
            }
            if (task.get() != null) task.get().cancel();
        }).delay(Duration.ofMillis(10)).repeat(Duration.ofMillis(10)).schedule());
        tasks.add(task.get());
        return done;
    }

    private final class Waiting implements LoginWaiting {
        @Override public WaitingEnvironment getEnvironment() { return new WaitingEnvironment(WaitingKind.LIMBO, null); }
        @Override public CompletionStage<Unit> enter(LoginChannel channel) {
            var nativeChannel = (NativeLoginAdapter.Channel) channel;
            if (!channel.isOwnerThread() || !channel.isRegistered()) throw new IllegalStateException("Waiting before native registration/owner");
            emit("WAITING_ENTER_REQUEST", Map.of("handle", channel.getNativeHandle().toString(), "registered", true, "ownerThread", true));
            if (mode.equals("waiting-fail")) return CompletableFuture.failedFuture(new LoginFailure("FIXTURE_WAITING_UNAVAILABLE"));
            var entered = new CompletableFuture<Unit>();
            waiting.spawnPlayer(nativeChannel.player(), new LimboSessionHandler() {
                @Override public void onSpawn(Limbo limbo, LimboPlayer player) {
                    player.disableFalling();
                    emit("LIMBO_SPAWN", Map.of("handle", channel.getNativeHandle().toString(), "registered", channel.isRegistered(), "ownerThread", channel.isOwnerThread()));
                    entered.complete(Unit.INSTANCE);
                }
            });
            return entered;
        }
        @Override public CompletionStage<Unit> present(LoginChannel channel, ConfirmationLink link) {
            if (!channel.isOwnerThread() || !channel.isRegistered()) throw new IllegalStateException("Challenge outside owner/native registration");
            ((NativeLoginAdapter.Channel) channel).player().sendMessage(Component.text("W08-P confirm in browser").clickEvent(ClickEvent.openUrl(link.getUri().toString())));
            emit("CHALLENGE_PRESENTED", Map.of("handle", channel.getNativeHandle().toString(), "ownerThread", true));
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
    }

    @Subscribe public EventTask shutdown(ProxyShutdownEvent event) {
        return EventTask.resumeWhenComplete(core.shutdown().thenCompose(unused->adapter.drainNativeEnds()).whenComplete((unused, failure) -> {
            tasks.forEach(ScheduledTask::cancel);
            services.shutdown();
            waiting.dispose();
        }).toCompletableFuture());
    }

    private synchronized void emit(String kind, Map<String, Object> fields) {
        var row = new LinkedHashMap<String, Object>();
        row.put("kind", kind);
        row.putAll(fields);
        logger.info("W08_P {}", gson.toJson(row));
    }
}
