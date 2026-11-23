// Isolated native-provider bootstrap: real main HTTP backend/core, original Limbo, no fake confirmation/admission.
package com.las.w09login;

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport;
import com.LZAlien.lASVCPlugin.gateway.login.*;
import com.LZAlien.lASVCPlugin.w08login.NativeLoginAdapter;
import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.*;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.*;
import com.velocitypowered.api.proxy.ProxyServer;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import kotlin.Unit;
import net.elytrium.limboapi.api.*;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.player.*;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

public final class RealLoginFlow {
    private final ProxyServer proxy;private final Logger logger;private final Gson json=new Gson();
    private final ThreadPoolExecutor services=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),Thread.ofPlatform().name("w09-http-service-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    private final String mode=System.getProperty("las.w09.mode");
    private GatewayHttpTransport transport;private LoginCoordinator core;private NativeLoginAdapter adapter;private Limbo waiting;
    private ConfirmationPoller poll;
    private GatewayHttpTransport executionTransport;private GatewayExecutionPoller execution;
    private final Map<NativeLoginAdapter.Channel, CompletableFuture<Boolean>> arrivals = new ConcurrentHashMap<>();
    private DurableNativeClosureLifecycle durableClosures;private GatewayHttpTransport closureTransport;
    @Inject public RealLoginFlow(ProxyServer proxy,Logger logger) {
        if(!Boolean.getBoolean("las.w09.login.fixture"))throw new IllegalStateException("W09 isolated provider only");this.proxy=proxy;this.logger=logger;
    }
    @Subscribe public void initialize(ProxyInitializeEvent event) {
        URI base=URI.create(System.getenv("LASLOG_W09_BACKEND_URI"));
        if(!base.getHost().equals("127.0.0.1") || !base.getScheme().equals("http"))throw new IllegalStateException("Loopback integration only");
        transport=new GatewayHttpTransport(Duration.ofMillis(1200),65536);
        var backend=new HttpLoginBackend(base,new GatewayServiceCredential(System.getenv("LASLOG_W09_GATEWAY_CREDENTIAL")),transport,Clock.systemUTC());
        NativeConnectionLifecycle lifecycle=backend;
        if(Boolean.getBoolean("las.w09.durableClosures")){
            try{
                var directory=java.nio.file.Files.createDirectories(java.nio.file.Path.of("closure-journal"));
                var policy=new NativeClosureLimits(64,65536,Duration.ofHours(12),Duration.ofMillis(100),Duration.ofMillis(1200),8);
                // Store binds the actual backend/gateway,not the test relay's ephemeral socket.
                URI owner=URI.create(System.getenv().getOrDefault("LASLOG_W09_JOURNAL_OWNER_URI",base.toString()));
                var journal=new NativeClosureJournal(directory,owner,UUID.fromString(System.getenv("LASLOG_W09_GATEWAY_CREDENTIAL").split("\\.")[0]),policy);
                closureTransport=new GatewayHttpTransport(Duration.ofMillis(1200),65536);
                var closureBackend=new HttpLoginBackend(base,new GatewayServiceCredential(System.getenv("LASLOG_W09_GATEWAY_CREDENTIAL")),closureTransport,Clock.systemUTC());
                NativeConnectionLifecycle observed=request->{
                    if(request.getReason().equals("NATIVE_CHANNEL_CLOSED"))emit("DURABLE_CLOSE_SEND",Map.of("handle",request.getNativeHandle().toString(),"operationId",request.getOperationId().toString()));
                    return closureBackend.endNativeConnection(request);
                };
                durableClosures=new DurableNativeClosureLifecycle(journal,observed,closureBackend,Clock.systemUTC(),policy);lifecycle=durableClosures;
                emit("DURABLE_CLOSURE_READY",Map.of("pendingRecords",journal.pending().size()));
            }catch(java.io.IOException failure){throw new IllegalStateException("Closure journal unavailable",failure);}
        }
        LimboFactory factory=(LimboFactory)proxy.getPluginManager().getPlugin("limboapi").orElseThrow().getInstance().orElseThrow();
        waiting=factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END,0,64,0,0,0)).setName("W09 real backend waiting").setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2).setReadTimeout(10000);
        String target=System.getenv("LASLOG_W09_TARGET_ID");
        TargetAdmission admission=target==null?request->CompletableFuture.failedFuture(new LoginFailure("ADMISSION_NOT_IMPLEMENTED")):backend;
        core=new LoginCoordinator(backend,admission,new Waiting(),Map.of("game",target==null?"registered-game":target),
            URI.create(System.getenv().getOrDefault("LASLOG_W09_CONFIRMATION_ORIGIN","https://confirmation.invalid")),new LoginLimits(Duration.ofMillis(1500),Duration.ofSeconds(30),16,Duration.parse(System.getenv().getOrDefault("LASLOG_W09_TRANSFER_TIMEOUT","PT1.5S"))),Clock.systemUTC(),services,
            end->emit("END_OBSERVED",Map.of("handle",end.getNativeHandle().toString(),"status",end.getStatus().name())));
        adapter=new NativeLoginAdapter(proxy,core,login->{
            int protocol=login.getConnection().getProtocolVersion().getProtocol();
            if(protocol!=758)throw new LoginFailure("UNVERIFIED_PROTOCOL_PROVENANCE");
            return new LoginHello(login.getUsername(),protocol,protocol,UuidSource.ABSENT,null);
        },this::emit,16,lifecycle,services,Duration.ofMillis(1500));
        adapter.register(this);
        if(Boolean.getBoolean("las.w09.execution")){
            executionTransport=new GatewayHttpTransport(Duration.ofSeconds(3),65536);
            var commands=new HttpLoginBackend(base,new GatewayServiceCredential(System.getenv("LASLOG_W09_GATEWAY_CREDENTIAL")),executionTransport,Clock.systemUTC());
            GatewayExecutionBackend observed=new GatewayExecutionBackend(){
                @Override public CompletionStage<List<ExecutionCommand>> pollExecution(Duration wait,int limit){return commands.pollExecution(wait,limit);}
                @Override public CompletionStage<Unit> acknowledgeExecution(ExecutionCommand command,ExecutionAck ack){return commands.acknowledgeExecution(command,ack).whenComplete((unused,failure)->{
                    emit(failure==null?"EXECUTION_ACKNOWLEDGED":"EXECUTION_ACK_UNCONFIRMED",Map.of("handle",command.getNativeHandle().toString(),"commandId",command.getCommandId().toString(),"executionVersion",Long.toString(command.getExecutionVersion()),"outcome",ack.getOutcome()));
                });}
            };
            execution=new GatewayExecutionPoller(observed,core,Duration.ofMillis(500),Duration.ofMillis(30),Duration.ofSeconds(4),16);
        }
        if(Boolean.getBoolean("las.w09.binding"))poll=new ConfirmationPoller(core,Duration.ofMillis(100),16,(channel,view)->{
            ((NativeLoginAdapter.Channel)channel).player().sendMessage(Component.text("W09-C identity confirmed; target admission still required"));
            emit("SERVER_CONFIRMATION_OBSERVED",Map.of("handle",channel.getNativeHandle().toString(),"ownerThread",channel.isOwnerThread()));
        });
        emit("INVENTORY",Map.of("plugins",proxy.getPluginManager().getPlugins().stream().map(plugin->plugin.getDescription().getId()).sorted().toList()));
    }
    @Subscribe(priority=Short.MAX_VALUE) public void names(PreLoginEvent event) {
        if(!event.getUsername().matches("W09B[A-Za-z0-9]{1,12}"))event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W09 integration names only")));
    }
    @Subscribe public void tamper(GameProfileRequestEvent event) {
        if("tamper".equals(mode)){event.setGameProfile(event.getGameProfile().withId(UUID.fromString("01234567-89ab-cdef-0123-456789abcdef")));emit("PROFILE_TAMPERED",Map.of("handle",event.getConnection().w08NativeSnapshot().handle().toString()));}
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
    @Subscribe public void arrived(ServerConnectedEvent event){
        var channel=adapter.find(event.getPlayer());if(channel!=null)emit("BACKEND_ARRIVED",Map.of("handle",channel.getNativeHandle().toString(),"target",event.getServer().getServerInfo().getName(),"uuid",event.getPlayer().getUniqueId().toString()));
        if (channel != null) channel.getOwner().execute(() -> {
            var transfer = arrivals.remove(channel);
            if (transfer != null) transfer.complete(event.getServer().getServerInfo().getName().equals("game"));
        });
    }
    private final class Waiting implements LoginWaiting {
        @Override public WaitingEnvironment getEnvironment(){return new WaitingEnvironment(WaitingKind.LIMBO,null);}
        @Override public CompletionStage<Unit> enter(LoginChannel channel) {
            if(!channel.isOwnerThread() || !channel.isRegistered())throw new IllegalStateException("Waiting outside owner/native registration");
            var done=new CompletableFuture<Unit>();
            waiting.spawnPlayer(((NativeLoginAdapter.Channel)channel).player(),new LimboSessionHandler(){
                private LimboPlayer waitingPlayer;
                @Override public void onSpawn(Limbo limbo,LimboPlayer player){
                    waitingPlayer = player;
                    player.disableFalling();player.getProxyPlayer().sendMessage(Component.text("W09-B awaiting confirmation service"));
                    channel.physicalClosed().thenRun(() -> {
                        var transfer = arrivals.remove(channel);
                        if (transfer != null) transfer.complete(false);
                    });
                    if(poll!=null && !poll.track(channel))throw new IllegalStateException("Confirmation tracking unavailable");
                    emit("WAITING_SPAWN",Map.of("handle",channel.getNativeHandle().toString(),"registered",channel.isRegistered(),"ownerThread",channel.isOwnerThread()));done.complete(Unit.INSTANCE);
                }
                @Override public void onChat(String message){
                    if(poll!=null && message.equals("/laslog-enter unknown")){
                        channel.getOwner().execute(()->core.admitTarget(channel,"unknown",permit -> {
                            throw new IllegalStateException("Unknown fixture target cannot receive a permit");
                        }).whenComplete((result,failure)->emit("UNKNOWN_TARGET_RESULT",Map.of("handle",channel.getNativeHandle().toString(),"reason",failure==null?result.getReasonCode():"UNAVAILABLE"))));return;
                    }
                    if(poll!=null && message.equals("/laslog-enter game")){
                        var nativeChannel = (NativeLoginAdapter.Channel) channel;
                        core.admitTarget(channel, "game", permit -> {
                            var target = proxy.getServer("game").orElseThrow();
                            if (!permit.claim("game")) return CompletableFuture.completedFuture(false);
                            var transfer = new CompletableFuture<Boolean>();
                            if (arrivals.putIfAbsent(nativeChannel, transfer) != null) throw new IllegalStateException("Fixture transfer pending");
                            waitingPlayer.disconnect(target);
                            return transfer;
                        }).whenComplete((result,failure)->emit("DIRECT_ADMISSION_RESULT",Map.of("handle",channel.getNativeHandle().toString(),"disposition",failure==null?result.getDisposition():"UNCONFIRMED","reason",failure==null && result.getReasonCode()!=null?result.getReasonCode():"UNAVAILABLE")));return;
                    }
                    if(poll==null || !(message.equals("/laslog-link retry") || message.equals("/laslog-link replace")))return;
                    channel.getOwner().execute(()->(message.endsWith("replace")?core.replaceChallenge(channel):core.retryChallengeDelivery(channel)).whenComplete((view,failure)->{
                        emit("CHALLENGE_ACTION",Map.of("handle",channel.getNativeHandle().toString(),"success",failure==null,"needsReplacement",failure==null && view.getChallengeNeedsReplacement()));
                    }));
                }
                @Override public void onDisconnect(){if(poll!=null)poll.untrack(channel);}
            });return done;
        }
        @Override public CompletionStage<Unit> present(LoginChannel channel,ConfirmationLink link){
            if(!channel.isOwnerThread() || !channel.isRegistered())throw new IllegalStateException("Challenge outside native registration/owner");
            ((NativeLoginAdapter.Channel)channel).player().sendMessage(Component.text("W09-C confirm current game connection").clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(link.getUri().toString())));
            emit("CHALLENGE_LINK_PRESENTED",Map.of("handle",channel.getNativeHandle().toString(),"ownerThread",channel.isOwnerThread()));return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
    }
    @Subscribe public EventTask shutdown(ProxyShutdownEvent event) {
        if(poll!=null)poll.close();
        if(execution!=null)execution.close();
        return EventTask.resumeWhenComplete(core.shutdown().thenCompose(unused->adapter.drainNativeEnds()).whenCompleteAsync((unused,failure)->{if(durableClosures!=null)durableClosures.close();services.shutdown();transport.shutdown();if(closureTransport!=null)closureTransport.shutdown();if(executionTransport!=null)executionTransport.shutdown();waiting.dispose();},services).toCompletableFuture());
    }
    private synchronized void emit(String kind,Map<String,Object> fields){var row=new LinkedHashMap<String,Object>();row.put("kind",kind);row.putAll(fields);logger.info("W09_B {}",json.toJson(row));}
}
