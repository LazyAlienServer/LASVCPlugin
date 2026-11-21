package com.LZAlien.lASVCPlugin.w08login;

import com.LZAlien.lASVCPlugin.gateway.login.*;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.ResultedEvent.ComponentResult;
import com.velocitypowered.api.event.connection.*;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.*;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.client.LoginInboundConnection;
import io.netty.util.AttributeKey;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import kotlin.Unit;
import net.kyori.adventure.text.Component;

/** Isolated W08-P provider adapter, compiled against the exact experimental P proxy only.
 * No reflection/name/IP/UUID-equality association, service implementation or production bootstrap.
 */
public final class NativeLoginAdapter {
    private static final AttributeKey<Boolean> CLAIM = AttributeKey.valueOf("las.w08.p.login-claimed");
    private final ProxyServer proxy;
    private final LoginCoordinator core;
    private final Function<PreLoginEvent, LoginHello> hellos;
    private final BiConsumer<String, Map<String, Object>> observations;
    private final ConcurrentMap<UUID, Channel> channels = new ConcurrentHashMap<>();
    private final int maximumTracked;
    private final NativeConnectionLifecycle lifecycle;
    private final Executor submissions;
    private final long nativeEndTimeoutMs;
    private final java.util.Set<CompletableFuture<Unit>> nativeEnds=ConcurrentHashMap.newKeySet();
    private volatile NativeSourceObserver sourceObserver=(handle,attempt,socket,player)->{};
    public void sourceObserver(NativeSourceObserver observer){this.sourceObserver=java.util.Objects.requireNonNull(observer);}

    public NativeLoginAdapter(ProxyServer proxy, LoginCoordinator core, Function<PreLoginEvent, LoginHello> hellos,
                              BiConsumer<String, Map<String, Object>> observations, int maximumTracked,
                              NativeConnectionLifecycle lifecycle, Executor submissions,java.time.Duration nativeEndTimeout) {
        if (maximumTracked < 1) throw new IllegalArgumentException("Explicit positive native context bound required");
        if(nativeEndTimeout==null || nativeEndTimeout.isNegative() || nativeEndTimeout.isZero() || nativeEndTimeout.toMillis()<1)throw new IllegalArgumentException("Explicit native end deadline required");
        this.proxy = proxy;
        this.core = core;
        this.hellos = hellos;
        this.observations = observations;
        this.maximumTracked = maximumTracked;
        this.lifecycle=java.util.Objects.requireNonNull(lifecycle);
        this.submissions=java.util.Objects.requireNonNull(submissions);
        this.nativeEndTimeoutMs=nativeEndTimeout.toMillis();
    }

    public void register(Object loadedOwner) {
        proxy.registerW08RequiredConsumer(loadedOwner, this::accept);
        proxy.getEventManager().register(loadedOwner, this);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public EventTask pre(PreLoginEvent event) {
        if (!event.getResult().isAllowed()) return null;
        if (!(event.getConnection() instanceof LoginInboundConnection inbound)) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("Unsupported native provider")));
            return null;
        }
        MinecraftConnection physical = inbound.w08PhysicalConnection();
        W08NativeSnapshot snapshot = inbound.w08NativeSnapshot();
        event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("Login not established")));
        return EventTask.resumeWhenComplete(onOwner(physical, () -> {
            if(lifecycle instanceof NativeClosureHealth health && !health.acceptingNativeWork()){physical.close(false);return CompletableFuture.completedFuture(Unit.INSTANCE);}
            Channel channel = new Channel(physical, snapshot.handle());
            final java.net.SocketAddress sourceSocket=physical.getChannel().remoteAddress();
            final java.net.SocketAddress sourcePlayer=physical.getRemoteAddress();
            synchronized (channels) {
                if (channels.size() >= maximumTracked || channels.putIfAbsent(channel.handle, channel) != null) {
                    physical.close(false);
                    return CompletableFuture.completedFuture(Unit.INSTANCE);
                }
            }
            // Independent physical signal: CLOSED delivery can be behind a pending RESULT receipt.
            physical.getChannel().closeFuture().addListener(ignored -> {
                submitNative(new NativeConnectionEnd(channel.nativeEndOperation,channel.handle,"NATIVE_CHANNEL_CLOSED",null,null,null,null))
                    .whenCompleteAsync((unused,failure)->emit(failure==null?"NATIVE_END_ACKNOWLEDGED":"NATIVE_END_UNCONFIRMED",channel),channel.getOwner());
                core.close(channel, "NATIVE_CHANNEL_CLOSED").whenCompleteAsync((status, failure) ->
                    emit("PHYSICAL_CLOSED", channel, "endStatus", failure == null ? status.name() : "UNCONFIRMED"), channel.getOwner());
            });
            emit("PRE", channel, "name", event.getUsername());
            final LoginHello hello;
            try { hello = hellos.apply(event); }
            catch (RuntimeException failure) {
                core.close(channel, "UNSUPPORTED_LOGIN_PROVENANCE");
                return CompletableFuture.completedFuture(Unit.INSTANCE);
            }
            return core.begin(channel, hello).handleAsync((decision, failure) -> {
                if (failure == null && channel.isActive()) {
                    if(sourceSocket instanceof java.net.InetSocketAddress actual && sourcePlayer instanceof java.net.InetSocketAddress observed) {
                        try{sourceObserver.observed(channel.handle,decision.getAttemptId(),actual,observed);}catch(RuntimeException ignored){/* Evidence is optional; never alter native login. */}
                    }
                    event.setResult(decision.getMode() == AuthenticationMode.PREMIUM
                        ? PreLoginEvent.PreLoginComponentResult.forceOnlineMode()
                        : PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
                    emit("ROUTED", channel, "mode", decision.getMode().name(), "source", hello.getUuidSource().name());
                } else {
                    core.close(channel, "ROUTING_UNAVAILABLE");
                    emit("ROUTE_ENDED", channel);
                }
                return Unit.INSTANCE;
            }, channel.getOwner());
        }));
    }

    private CompletionStage<W08NativeReceipt> accept(W08NativeObservationEvent event) {
        W08NativeSnapshot fact = event.snapshot();
        W08NativeReceipt receipt = new W08NativeReceipt(fact.handle(), fact.sequence(), event.kind());
        Channel channel = channels.get(fact.handle());
        observations.accept("NATIVE_FACT", Map.of("handle", fact.handle().toString(), "eventKind", event.kind(),
            "outcome", fact.outcome(), "sequence", fact.sequence(), "associated", channel != null));
        if (event.kind().equals("CLOSED")) {
            if (channel != null) {channels.remove(channel.handle, channel);core.close(channel,"NATIVE_FACT_CLOSED");}
            return terminalFact(event,receipt);
        }
        boolean established = fact.outcome().equals("OFFLINE_ESTABLISHED") || fact.outcome().equals("SESSION_VERIFIED");
        if (!established) {
            // Key failures can precede PreLogin. There is no attempt to invent in that case.
            if(channel!=null)core.close(channel,"NATIVE_AUTHENTICATION_ENDED");
            return terminalFact(event,receipt);
        }
        if (channel == null) {
            if (fact.closed()) return CompletableFuture.completedFuture(receipt);
            return CompletableFuture.failedFuture(new LoginFailure("UNASSOCIATED_ESTABLISHED_IDENTITY"));
        }
        NativeIdentity identity = new NativeIdentity(fact.handle(), fact.sequence(),
            fact.online() ? AuthenticationMode.PREMIUM : AuthenticationMode.OFFLINE, fact.originalUuid(), fact.originalName());
        return core.recordNativeIdentity(channel, identity).handleAsync((unused, failure) -> {
            if (failure == null) {
                emit("OUTCOME_ACCEPTED", channel);
                return CompletableFuture.completedFuture(receipt);
            }
            // Receipt declares a terminal local disposition, never a fabricated backend acceptance.
            return core.close(channel, "NATIVE_OUTCOME_UNCONFIRMED").thenApplyAsync(ended -> {
                emit("OUTCOME_ABANDONED", channel, "active", channel.isActive());
                return receipt;
            }, channel.getOwner());
        }, channel.getOwner()).thenCompose(Function.identity());
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public EventTask login(LoginEvent event) {
        Channel channel = find(event.getPlayer());
        if (channel == null || !event.getResult().isAllowed()) {
            event.setResult(ComponentResult.denied(Component.text("Login context unavailable")));
            if (channel != null) core.close(channel, "NATIVE_LOGIN_DENIED");
            return null;
        }
        ConnectedPlayer player = (ConnectedPlayer) event.getPlayer();
        event.setResult(ComponentResult.denied(Component.text("Identity registration pending")));
        return EventTask.resumeWhenComplete(onOwner(channel.physical, () -> {
            if (channel.player != null && channel.player != player) return CompletableFuture.failedFuture(new LoginFailure("PLAYER_ALIAS_CONFLICT"));
            channel.player = player;
            emit("LOGIN_ENTER", channel, "registered", channel.isRegistered());
            EffectiveIdentity effective = new EffectiveIdentity(player.getUniqueId(), player.getUsername(),
                player.isOnlineMode() ? AuthenticationMode.PREMIUM : AuthenticationMode.OFFLINE);
            return core.finishIdentity(channel, effective).handleAsync((view, failure) -> {
                if (failure == null && channel.isActive() && (!(lifecycle instanceof NativeClosureHealth health) || health.acceptingNativeWork())) {
                    event.setResult(ComponentResult.allowed());
                    emit("LOGIN_READY", channel, "registered", channel.isRegistered(), "phase", view.getPhase().name());
                } else {core.close(channel,"NATIVE_CLOSURE_CAPTURE_UNAVAILABLE");emit("LOGIN_REFUSED", channel);}
                return Unit.INSTANCE;
            }, channel.getOwner());
        }));
    }

    @Subscribe public void post(PostLoginEvent event) {
        Channel channel = find(event.getPlayer());
        if (channel == null) { event.getPlayer().disconnect(Component.text("Login context unavailable")); return; }
        // Deliberately no EventTask: the initial server is selected only AFTER PostLogin completes.
        channel.getOwner().execute(() -> {
            emit("POST_REGISTERED", channel, "registered", channel.isRegistered());
            core.snapshot(channel).thenAcceptAsync(view -> {
                if (view.getPhase() == LoginPhase.WAITING_CONFIRMATION) {
                    core.presentWaiting(channel).whenComplete((shown, failure) ->
                        emit("WAITING_READY", channel, "success", failure == null));
                }
            }, channel.getOwner());
        });
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public EventTask target(ServerPreConnectEvent event) {
        Channel channel = find(event.getPlayer());
        var selected = event.getResult().getServer();
        // Fail closed even if owner dispatch is rejected or an event continuation fails.
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        if (channel == null) return null;
        return EventTask.resumeWhenComplete(onOwner(channel.physical, () -> {
            if(lifecycle instanceof NativeClosureHealth health && !health.acceptingNativeWork())return CompletableFuture.completedFuture(Unit.INSTANCE);
            if (selected.isEmpty()) { core.invalidate(channel); return CompletableFuture.completedFuture(Unit.INSTANCE); }
            String key = selected.get().getServerInfo().getName();
            PendingTransfer pending = channel.pending;
            if (pending != null && pending.key.equals(key) && pending.permit.claim(key)) {
                event.setResult(ServerPreConnectEvent.ServerResult.allowed(selected.get()));
                emit("TARGET_PERMIT_CLAIMED", channel, "target", key);
            } else {
                event.setResult(ServerPreConnectEvent.ServerResult.denied());
                emit("TARGET_INTERCEPTED", channel, "target", key);
                // Avoid recursive authorization of our own guarded request; redirects cannot consume its permit.
                if (pending == null) core.requestTarget(channel, key).thenAccept(result ->
                    emit("TARGET_RESULT", channel, "disposition", result.getDisposition()));
            }
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }));
    }

    public Channel find(Player player) {
        if (!(player instanceof ConnectedPlayer connected)) return null;
        W08NativeSnapshot snapshot = player.w08NativeSnapshot();
        Channel channel = snapshot == null ? null : channels.get(snapshot.handle());
        return channel != null && channel.physical == connected.getConnection()
            && (channel.player == null || channel.player == player) ? channel : null;
    }
    @Subscribe public void transferArrived(ServerPostConnectEvent event){
        Channel channel=find(event.getPlayer());if(channel==null)return;
        channel.getOwner().execute(()->{
            PendingTransfer pending=channel.pending;
            if(pending!=null && pending.arrival!=null)pending.arrival.complete(pending.key.equals(channel.currentBackend()));
        });
    }
    @Subscribe public EventTask transferFailed(KickedFromServerEvent event){
        Channel channel=find(event.getPlayer());if(channel==null || !event.kickedDuringServerConnect())return null;
        return EventTask.resumeWhenComplete(onOwner(channel.physical,()->{
            PendingTransfer pending=channel.pending;
            if(pending!=null && pending.arrival!=null){
                event.setResult(KickedFromServerEvent.Notify.create(Component.text("Target connection failed")));
                pending.arrival.complete(false);
            }
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }));
    }

    public void probeOwners() {
        for (Channel channel : channels.values()) channel.getOwner().execute(() ->
            emit("OWNER_PULSE", channel, "active", channel.isActive()));
    }

    private CompletionStage<W08NativeReceipt> terminalFact(W08NativeObservationEvent event,W08NativeReceipt receipt) {
        var fact=event.snapshot();
        return submitNative(new NativeConnectionEnd(UUID.randomUUID(),fact.handle(),"NATIVE_FACT_ENDED",fact.sequence(),event.kind(),fact.outcome(),event.closeCause()))
            .handle((unused,failure)->{
                observations.accept(failure==null?"NATIVE_FACT_END_ACKNOWLEDGED":"NATIVE_FACT_END_UNCONFIRMED",Map.of("handle",fact.handle().toString(),"eventKind",event.kind()));
                // Terminal local disposition; an unconfirmed HTTP submission is never called a server ACK.
                return receipt;
            });
    }
    private CompletionStage<Unit> submitNative(NativeConnectionEnd request) {
        var done=new CompletableFuture<Unit>();nativeEnds.add(done);done.orTimeout(nativeEndTimeoutMs,TimeUnit.MILLISECONDS);
        done.whenComplete((unused,failure)->nativeEnds.remove(done));
        if(lifecycle instanceof DurableNativeClosureLifecycle && (request.getReason().equals("NATIVE_CHANNEL_CLOSED") || "CLOSED".equals(request.getKind()))){
            // This port only enqueues on its private bounded disk lane. Do not put observed
            // capture behind the general service queue or discard it after a caller timeout.
            try{lifecycle.endNativeConnection(request).whenComplete((unused,failure)->{if(failure==null)done.complete(Unit.INSTANCE);else done.completeExceptionally(failure);});}
            catch(RuntimeException failure){done.completeExceptionally(failure);}return done;
        }
        try{submissions.execute(()->{
            if(done.isDone())return;
            try{lifecycle.endNativeConnection(request).whenComplete((unused,failure)->{if(failure==null)done.complete(Unit.INSTANCE);else done.completeExceptionally(failure);});}
            catch(RuntimeException failure){done.completeExceptionally(failure);}
        });}catch(RuntimeException failure){done.completeExceptionally(failure);}
        return done;
    }
    public CompletionStage<Void> drainNativeEnds() {
        // Shutdown must wait for actual close callbacks before taking the submission snapshot.
        // A queued disconnect/business END can complete before Netty's physical close listener.
        CompletableFuture<?>[] physical=channels.values().stream().map(channel->
            onOwner(channel.physical,channel::physicalClosed).orTimeout(nativeEndTimeoutMs,TimeUnit.MILLISECONDS)
        ).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(physical).thenCompose(unused->
            CompletableFuture.allOf(nativeEnds.toArray(CompletableFuture[]::new)));
    }

    private <T> CompletableFuture<T> onOwner(MinecraftConnection physical, Callable<CompletionStage<T>> action) {
        CompletableFuture<T> done = new CompletableFuture<>();
        try {
            physical.eventLoop().execute(() -> {
                try { action.call().whenComplete((value, failure) -> {
                    if (failure == null) done.complete(value); else done.completeExceptionally(failure);
                }); } catch (Exception failure) { done.completeExceptionally(failure); }
            });
        } catch (RuntimeException failure) { done.completeExceptionally(failure); }
        return done;
    }

    private void emit(String kind, Channel channel, Object... pairs) {
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("handle", channel.handle.toString());
        row.put("ownerThread", channel.isOwnerThread());
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
        observations.accept(kind, row);
    }

    private record PendingTransfer(String key, TransferPermit permit,CompletableFuture<Boolean> arrival) { }

    public final class Channel implements LoginChannel {
        private final MinecraftConnection physical;
        private final UUID handle;
        private final UUID nativeEndOperation=UUID.randomUUID();
        private volatile ConnectedPlayer player;
        private PendingTransfer pending;
        private java.util.function.Consumer<RegisteredServer> waitingExit;
        private Channel(MinecraftConnection physical, UUID handle) { this.physical = physical; this.handle = handle; }
        @Override public UUID getNativeHandle() { return handle; }
        @Override public Executor getOwner() { return physical.eventLoop(); }
        @Override public boolean claimLogin() { return physical.getChannel().attr(CLAIM).compareAndSet(null, Boolean.TRUE); }
        @Override public boolean isOwnerThread() { return physical.eventLoop().inEventLoop(); }
        @Override public boolean isActive() { return physical.getChannel().isActive() && !physical.isClosed(); }
        @Override public boolean isRegistered() {
            return player != null && proxy.getPlayer(player.getUniqueId()).orElse(null) == player;
        }
        @Override public String currentBackend() {
            return player == null ? null : player.getCurrentServer().map(server -> server.getServerInfo().getName()).orElse(null);
        }
        public Player player() { return player; }
        /** Register the exact current waiting adapter's public exit hook;never a target-authorization bypass. */
        public void waitingExit(java.util.function.Consumer<RegisteredServer> exit){
            if(!isOwnerThread())throw new IllegalStateException("Waiting exit outside native owner");waitingExit=exit;
        }
        @Override public CompletionStage<Boolean> transfer(String targetKey, TransferPermit permit) {
            if (!isOwnerThread() || !isActive() || !isRegistered()) return CompletableFuture.completedFuture(false);
            var target = proxy.getServer(targetKey);
            if (target.isEmpty()) return CompletableFuture.completedFuture(false);
            var exit=waitingExit;waitingExit=null;
            PendingTransfer request = new PendingTransfer(targetKey, permit,exit==null?null:new CompletableFuture<>());
            pending = request;
            if(exit!=null){
                try{exit.accept(target.get());}
                catch(RuntimeException failure){if(pending==request)pending=null;return CompletableFuture.failedFuture(failure);}
                return request.arrival.handleAsync((arrived,failure)->{if(pending==request)pending=null;return failure==null && Boolean.TRUE.equals(arrived);},getOwner());
            }
            return player.createConnectionRequest(target.get()).connect().handleAsync((result, failure) -> {
                if (pending == request) pending = null;
                return failure == null && result.isSuccessful();
            }, getOwner());
        }
        @Override public void disconnect(String reason) {
            if (!isOwnerThread()) throw new IllegalStateException("Native disconnect outside physical owner");
            if (player == null) physical.close(false); else player.disconnect(Component.text(reason));
        }
        @Override public CompletionStage<Unit> physicalClosed() {
            if(!isOwnerThread())throw new IllegalStateException("Physical close observation outside native owner");
            var result=new CompletableFuture<Unit>();physical.getChannel().closeFuture().addListener(done->{
                if(done.isSuccess())result.complete(Unit.INSTANCE);else result.completeExceptionally(done.cause());
            });return result;
        }
    }
}
