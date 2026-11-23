package com.LZAlien.lASVCPlugin.provider.velocityp;

import com.LZAlien.lASVCPlugin.gateway.login.*;
import com.LZAlien.lASVCPlugin.gateway.runtime.*;
import com.LZAlien.lASVCPlugin.w08login.NativeLoginAdapter;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.client.LoginInboundConnection;
import com.velocitypowered.proxy.connection.client.OriginalLogin;
import com.velocitypowered.proxy.connection.client.W08TransferGate;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import kotlin.Unit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** Source-pinned native candidate; not an upstream-supported SPI. */
public final class VelocityPProvider implements GatewayNativeProvider {
    private static final String PROXY_SHA="07240726db4cd6bc4b84b8588fda9aa437e5bf7c2bf38f0f7c2d3dbbfd58208e";
    static final String LIMBO_SHA="1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18";
    @Override public String getId() { return "velocity-native-cutover-snapshot16"; }
    @Override public GatewayPlatform prepare(ProxyServer proxy, GatewaySettings settings, BiConsumer<String,Map<String,Object>> observations) {
        verifyArtifact(proxy.getClass(), PROXY_SHA);
        if (((VelocityServer) proxy).getConfiguration().isProxyProtocol()) {
            throw new IllegalStateException("Native login provenance requires direct Minecraft ingress");
        }
        if (!Boolean.getBoolean("las.w08.native") || !Boolean.getBoolean("las.w08.native.lifecycle")
                || !"lasvcplugin".equals(System.getProperty("las.w08.consumer.owner"))) {
            throw new IllegalStateException("Native provider owner not configured");
        }
        RegisteredServer target = settings.getWaitingServer() == null ? null : proxy.getServer(settings.getWaitingServer()).orElseThrow();
        return new Platform((VelocityServer)proxy, target, settings, observations);
    }
    static void verifyArtifact(Class<?> type,String expected){
        try{
            URI source=type.getProtectionDomain().getCodeSource().getLocation().toURI();
            if(!"file".equals(source.getScheme()))throw new IllegalStateException("Native provider location unsupported");
            Path path=Path.of(source);if(!Files.isRegularFile(path))throw new IllegalStateException("Native provider must be the pinned JAR");
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            try(var input=Files.newInputStream(path)){byte[] bytes=new byte[65536];int count;while((count=input.read(bytes))!=-1)sha.update(bytes,0,count);}
            if(!HexFormat.of().formatHex(sha.digest()).equals(expected))throw new IllegalStateException("Native provider artifact mismatch");
        }catch(Exception failure){throw new IllegalStateException("Native provider verification failed");}
    }

    private static final class Platform implements GatewayPlatform, LoginWaiting, SourceAwarePlatform, W08TransferGate {
        private final VelocityServer proxy;
        private final GatewaySettings settings;
        private final BiConsumer<String,Map<String,Object>> observations;
        private final RegisteredServer external;
        private final WaitingEnvironment environment;
        private final VirtualWaiting virtual;
        private final Component confirmationPrefix;
        private final Component confirmationLabel;
        private final Component confirmationSuffix;
        private final ConcurrentMap<NativeLoginAdapter.Channel, Waiting> waits = new ConcurrentHashMap<>();
        private NativeLoginAdapter adapter;
        private LoginCoordinator core;
        private ConfirmationPoller confirmations;
        private Object owner;
        private boolean commandRegistered;
        private boolean gateRegistered;
        private volatile boolean closed;

        private static final class Waiting {
            final CompletableFuture<Unit> entered = new CompletableFuture<>();
            final CompletableFuture<InitialRoute> initial = new CompletableFuture<>();
            final RegisteredServer original;

            Waiting(RegisteredServer original) { this.original = original; }
            boolean attempted;
        }
        private NativeSourceObserver sourceObserver=(handle,attempt,socket,player)->{};
        @Override public boolean getProxyProtocolEnabled() { return proxy.getConfiguration().isProxyProtocol(); }
        @Override public void installSourceObserver(NativeSourceObserver observer){sourceObserver=java.util.Objects.requireNonNull(observer);if(adapter!=null)adapter.sourceObserver(observer);}
        Platform(VelocityServer proxy, RegisteredServer external, GatewaySettings settings, BiConsumer<String,Map<String,Object>> observations) {
            this.proxy = proxy;
            this.settings = settings;
            this.observations = observations;
            this.external = external;
            this.environment = external == null ? new WaitingEnvironment(WaitingKind.LIMBO, null)
                : new WaitingEnvironment(WaitingKind.EXTERNAL, external.getServerInfo().getName());
            this.virtual = external == null ? new VirtualWaiting(proxy, settings) : null;
            var message = settings.getConfirmationMessage();
            this.confirmationPrefix = message.getPrefix().isEmpty() ? null : Component.text(message.getPrefix(), NamedTextColor.WHITE);
            this.confirmationLabel = Component.text(message.getLabel(), NamedTextColor.AQUA)
                .decorate(TextDecoration.UNDERLINED)
                .hoverEvent(HoverEvent.showText(Component.text("在浏览器打开 LAS LOG，仅确认当前游戏连接")));
            this.confirmationSuffix = message.getSuffix().isEmpty() ? null : Component.text(message.getSuffix(), NamedTextColor.WHITE);
        }
        @Override public LoginWaiting getWaiting() { return this; }
        @Override public WaitingEnvironment getEnvironment() { return environment; }
        @Override public void register(Object owner,LoginCoordinator core,NativeConnectionLifecycle lifecycle,Executor services,ConfirmationPoller confirmations){
            this.owner=owner;this.core=core;this.confirmations=confirmations;
            if(proxy.getCommandManager().hasCommand("laslog"))throw new IllegalStateException("LASLOG command already owned");
            adapter=new NativeLoginAdapter(proxy,core,event->{
                var inbound = (LoginInboundConnection) event.getConnection();
                var original = OriginalLogin.consume(inbound.w08PhysicalConnection());
                if (original == null || original.protocol() != inbound.getProtocolVersion().getProtocol()
                        || !original.username().equals(event.getUsername())
                        || !Objects.equals(original.declaredUuid(), event.getUniqueId())) {
                    throw new LoginFailure("UNVERIFIED_PROTOCOL_PROVENANCE");
                }
                var uuid = original.declaredUuid();
                return new LoginHello(original.username(), original.protocol(), original.protocol(),
                    uuid == null ? UuidSource.ABSENT : UuidSource.CLIENT, uuid);
            },observations,settings.getLogin().getMaximumConnections(),lifecycle,services,settings.getLogin().getServiceTimeout());
            adapter.sourceObserver(sourceObserver);
            adapter.register(owner);
            var root = BrigadierCommand.literalArgumentBuilder("laslog").executes(context -> command(context.getSource()));
            root.then(LiteralArgumentBuilder.<CommandSource>literal("link").executes(context -> command(context.getSource()))
                .then(LiteralArgumentBuilder.<CommandSource>literal("retry").executes(context -> command(context.getSource(), "link", "retry")))
                .then(LiteralArgumentBuilder.<CommandSource>literal("replace").executes(context -> command(context.getSource(), "link", "replace"))));
            var command = new BrigadierCommand(root);
            var meta = proxy.getCommandManager().metaBuilder("laslog").plugin(owner).build();
            if (virtual != null) virtual.register(meta, command);
            proxy.getCommandManager().register(meta, command);
            commandRegistered = true;
            W08TransferGate.register(proxy, owner, this);
            gateRegistered = true;
        }
        @Override public CompletionStage<InitialRoute> initialRoute(ConnectedPlayer player, RegisteredServer selected) {
            var channel = adapter.find(player);
            if (channel == null || !usable(channel) || !adapter.acceptingNativeWork()) {
                return CompletableFuture.failedFuture(new LoginFailure("WAITING_OWNER_UNAVAILABLE"));
            }
            return core.snapshot(channel).thenComposeAsync(view -> {
                if (!usable(channel)) throw new LoginFailure("NATIVE_LOGIN_NOT_REGISTERED");
                emit("POST_REGISTERED", channel, Map.of("registered", true));
                if (view.getPhase() == LoginPhase.IDENTITY_CONFIRMED) {
                    return CompletableFuture.completedFuture(new InitialRoute(selected, false));
                }
                if (view.getPhase() != LoginPhase.WAITING_CONFIRMATION) throw new LoginFailure("WAITING_NOT_AVAILABLE");
                if (external != null && proxy.getServer(environment.getTargetKey()).orElse(null) != external) {
                    throw new LoginFailure("WAITING_SERVER_UNAVAILABLE");
                }
                if (external == null && selected == null) throw new LoginFailure("INITIAL_SERVER_UNAVAILABLE");
                var wait = new Waiting(selected);
                if (waits.putIfAbsent(channel, wait) != null) throw new LoginFailure("WAITING_ALREADY_ENTERED");
                channel.physicalClosed().whenComplete((unused, failure) -> clear(channel, wait));
                core.presentWaiting(channel).whenCompleteAsync((shown, failure) -> {
                    emit("WAITING_READY", channel, Map.of("success", failure == null));
                    if (failure != null && waits.get(channel) == wait) closeWaiting(channel);
                }, channel.getOwner());
                return external == null ? wait.initial : CompletableFuture.completedFuture(new InitialRoute(external, true));
            }, channel.getOwner());
        }

        @Override public void initialCancelled(ConnectedPlayer player, InitialRoute route) {
            var channel = adapter.find(player);
            if (channel == null || !usable(channel)) return;
            if (route.waiting() && waits.containsKey(channel)) closeWaiting(channel);
            else if (channel.currentBackend() == null) core.close(channel, "INITIAL_SERVER_UNAVAILABLE");
        }

        @Override public CompletionStage<Admission> authorize(Attempt attempt) {
            var channel = adapter.find(attempt.player());
            if (channel == null || !usable(channel) || !adapter.acceptingNativeWork()) return CompletableFuture.completedFuture(null);
            var wait = waits.get(channel);
            if (attempt.dedicatedWaiting()) {
                if (attempt.target() != external || attempt.original() != external || wait == null || wait.attempted) {
                    return CompletableFuture.completedFuture(null);
                }
                return CompletableFuture.completedFuture(new Admission() {
                    @Override public boolean claim() {
                        if (!usable(channel) || !adapter.acceptingNativeWork() || waits.get(channel) != wait || wait.attempted
                                || wait.entered.isDone() || channel.currentBackend() != null) return false;
                        wait.attempted = true;
                        return true;
                    }
                    @Override public void cancelled() { closeWaiting(channel); }
                    @Override public void settled(VelocityServerConnection backend, boolean arrived) {
                        if (waits.get(channel) != wait || !usable(channel)) return;
                        if (!arrived || backend.getServer() != external || channel.player().getConnectedServer() != backend) {
                            closeWaiting(channel);
                            return;
                        }
                        emit("WAITING_BACKEND_ARRIVED", channel, Map.of("target", environment.getTargetKey()));
                        wait.entered.complete(Unit.INSTANCE);
                    }
                });
            }
            if (external != null && (attempt.target() == external
                    || attempt.target().getServerInfo().getAddress().equals(external.getServerInfo().getAddress()))) {
                return CompletableFuture.completedFuture(null);
            }
            String target = attempt.target().getServerInfo().getName();
            var decision = new CompletableFuture<Admission>();
            var settlement = new CompletableFuture<Boolean>();
            core.admitTarget(channel, target, permit -> {
                decision.complete(new Admission() {
                    @Override public boolean claim() {
                        if (!usable(channel) || !adapter.acceptingNativeWork() || !permit.claim(target)) return false;
                        emit("TARGET_PERMIT_CLAIMED", channel, Map.of("target", target));
                        return true;
                    }
                    @Override public void cancelled() { settlement.complete(false); }
                    @Override public void settled(VelocityServerConnection backend, boolean arrived) {
                        boolean reached = arrived && backend.getServer() == attempt.target();
                        settlement.complete(reached);
                    }
                });
                return settlement;
            }).whenCompleteAsync((result, failure) -> {
                decision.complete(null);
                if (failure == null) {
                    var fields = Map.<String,Object>of("target", target, "disposition", result.getDisposition(),
                        "reason", result.getReasonCode() == null ? "NONE" : result.getReasonCode());
                    emit("DIRECT_ADMISSION_RESULT", channel, fields);
                    if ("CONNECTED".equals(result.getDisposition())) emit("BACKEND_ARRIVED", channel, Map.of("target", target));
                    else if (result.getReasonCode() != null && usable(channel)) {
                        channel.player().sendMessage(Component.text("未获准进入目标服务器：" + result.getReasonCode(), NamedTextColor.YELLOW));
                    }
                } else {
                    emit("DIRECT_ADMISSION_RESULT", channel, Map.of("target", target, "disposition", "UNCONFIRMED", "reason", "UNAVAILABLE"));
                }
            }, channel.getOwner());
            return decision;
        }

        @Override public CompletionStage<Unit> enter(LoginChannel value) {
            var channel = (NativeLoginAdapter.Channel)value;
            var wait = waits.get(channel);
            if (wait == null || !usable(channel)) throw new LoginFailure("WAITING_OWNER_UNAVAILABLE");
            if (virtual != null) virtual.enter(channel, wait.entered, args -> action(channel, args));
            return wait.entered.thenApplyAsync(ignored -> {
                if (!usable(channel) || !confirmations.track(channel)) throw new LoginFailure("CONFIRMATION_CAPACITY");
                return Unit.INSTANCE;
            }, channel.getOwner());
        }

        @Override public void confirmed(LoginChannel value) {
            var channel = (NativeLoginAdapter.Channel)value;
            var wait = waits.get(channel);
            if (wait == null || !usable(channel) || !wait.entered.isDone() || wait.entered.isCompletedExceptionally()) return;
            if (external != null) {
                channel.player().sendMessage(Component.text("已确认本次连接。请用 /server <服务器> 或菜单选择目标；目标权限仍需检查。", NamedTextColor.GREEN));
                clear(channel, wait);
            } else {
                channel.player().sendMessage(Component.text("已确认本次连接。正在恢复代理的初始路由；目标权限仍需检查。", NamedTextColor.GREEN));
                virtual.release(channel).whenCompleteAsync((unused, failure) -> {
                    if (failure == null && usable(channel) && waits.get(channel) == wait) {
                        wait.initial.complete(new InitialRoute(wait.original, false));
                        clear(channel, wait);
                    }
                    else closeWaiting(channel);
                }, channel.getOwner());
            }
        }

        private boolean usable(NativeLoginAdapter.Channel channel) {
            return !closed && channel.isOwnerThread() && channel.isActive() && channel.isRegistered();
        }

        private void clear(NativeLoginAdapter.Channel channel, Waiting wait) {
            if (!waits.remove(channel, wait)) return;
            confirmations.untrack(channel);
            wait.entered.completeExceptionally(new LoginFailure("WAITING_ENDED"));
            wait.initial.completeExceptionally(new LoginFailure("WAITING_ENDED"));
            if (virtual != null) virtual.clear(channel);
        }

        private void closeWaiting(NativeLoginAdapter.Channel channel) {
            if (channel.isActive()) channel.disconnect("WAITING_UNAVAILABLE");
            core.close(channel, "WAITING_UNAVAILABLE");
        }

        private int command(CommandSource source, String... args) {
            if (source instanceof Player player) {
                var channel = adapter.find(player);
                if (channel != null) channel.getOwner().execute(() -> action(channel, args));
            }
            return 1;
        }

        private void emit(String kind, NativeLoginAdapter.Channel channel, Map<String,Object> fields) {
            var row = new LinkedHashMap<>(fields);
            row.put("handle", channel.getNativeHandle().toString());
            row.put("ownerThread", channel.isOwnerThread());
            observations.accept(kind, row);
        }

        private static CompletableFuture<Unit> completed() { return CompletableFuture.completedFuture(Unit.INSTANCE); }
        private void action(NativeLoginAdapter.Channel channel,String[] args){
            if(closed || !channel.isActive() || !channel.isRegistered())return;
            CompletionStage<?> result;
            if (args.length == 2 && args[0].equals("link") && args[1].equals("retry")) result = core.retryChallengeDelivery(channel);
            else if (args.length == 2 && args[0].equals("link") && args[1].equals("replace")) result = core.replaceChallenge(channel);
            else { channel.player().sendMessage(Component.text("身份确认：/laslog link retry 或 /laslog link replace")); return; }
            result.whenCompleteAsync((unused,failure)->{if(failure!=null && channel.isActive())channel.player().sendMessage(Component.text("LASLOG操作未确认，请显式重试或重新检查。"));},channel.getOwner());
        }
        @Override public CompletionStage<Unit> present(LoginChannel channel,ConfirmationLink link){
            if(!channel.isOwnerThread() || !channel.isRegistered())throw new IllegalStateException("Challenge requires registered owner");
            var action = confirmationLabel.clickEvent(ClickEvent.openUrl(link.getUri().toString()));
            Component message = confirmationPrefix == null
                ? (confirmationSuffix == null ? action : Component.empty().append(action))
                : confirmationPrefix.append(action);
            if (confirmationSuffix != null) message = message.append(confirmationSuffix);
            ((NativeLoginAdapter.Channel)channel).player().sendMessage(message);
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
        @Override public CompletionStage<Void> drainNativeEnds(){return adapter==null?CompletableFuture.completedFuture(null):adapter.drainNativeEnds();}
        @Override public void close(){
            if (closed) return;
            closed = true;
            if (gateRegistered) W08TransferGate.unregister(proxy, this);
            if (owner != null) {
                proxy.getEventManager().unregisterListener(owner, this);
                if (adapter != null) proxy.getEventManager().unregisterListener(owner, adapter);
            }
            if (commandRegistered) proxy.getCommandManager().unregister("laslog");
            if (virtual != null) virtual.close();
        }
    }
}
