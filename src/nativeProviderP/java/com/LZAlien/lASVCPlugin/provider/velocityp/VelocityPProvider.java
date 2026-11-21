package com.LZAlien.lASVCPlugin.provider.velocityp;

import com.LZAlien.lASVCPlugin.gateway.login.*;
import com.LZAlien.lASVCPlugin.gateway.runtime.*;
import com.LZAlien.lASVCPlugin.w08login.NativeLoginAdapter;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.*;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import kotlin.Unit;
import net.elytrium.limboapi.api.*;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.player.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;

/** Configurable adapter for the exact reviewed P/Limbo combination,not an upstream-supported SPI. */
public final class VelocityPProvider implements GatewayNativeProvider {
    private static final String PROXY_SHA="23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0";
    private static final String LIMBO_SHA="1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18";
    @Override public String getId(){return "velocity-p-snapshot16";}
    @Override public GatewayPlatform prepare(ProxyServer proxy,GatewaySettings settings,BiConsumer<String,Map<String,Object>> observations){
        verifyArtifact(proxy.getClass(),PROXY_SHA);
        Object limbo=proxy.getPluginManager().getPlugin("limboapi").orElseThrow(()->new IllegalStateException("LimboAPI required")).getInstance().orElseThrow();
        verifyArtifact(limbo.getClass(),LIMBO_SHA);
        if(!Boolean.getBoolean("las.w08.native") || !Boolean.getBoolean("las.w08.native.lifecycle") || !"lasvcplugin".equals(System.getProperty("las.w08.consumer.owner")))throw new IllegalStateException("Native provider owner not configured");
        return new Platform(proxy,(LimboFactory)limbo,settings,observations);
    }
    private static void verifyArtifact(Class<?> type,String expected){
        try{
            URI source=type.getProtectionDomain().getCodeSource().getLocation().toURI();
            if(!"file".equals(source.getScheme()))throw new IllegalStateException("Native provider location unsupported");
            Path path=Path.of(source);if(!Files.isRegularFile(path))throw new IllegalStateException("Native provider must be the pinned JAR");
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            try(var input=Files.newInputStream(path)){byte[] bytes=new byte[65536];int count;while((count=input.read(bytes))!=-1)sha.update(bytes,0,count);}
            if(!HexFormat.of().formatHex(sha.digest()).equals(expected))throw new IllegalStateException("Native provider artifact mismatch");
        }catch(Exception failure){throw new IllegalStateException("Native provider verification failed");}
    }

    private static final class Platform implements GatewayPlatform,LoginWaiting,SourceAwarePlatform {
        private final ProxyServer proxy;private final GatewaySettings settings;private final BiConsumer<String,Map<String,Object>> observations;
        private final Limbo waiting;private NativeLoginAdapter adapter;private LoginCoordinator core;private ConfirmationPoller confirmations;
        private Object owner;private boolean commandRegistered;private boolean closed;
        private NativeSourceObserver sourceObserver=(handle,attempt,socket,player)->{};
        @Override public boolean getProxyProtocolEnabled(){return ((com.velocitypowered.proxy.VelocityServer)proxy).getConfiguration().isProxyProtocol();}
        @Override public void installSourceObserver(NativeSourceObserver observer){sourceObserver=java.util.Objects.requireNonNull(observer);if(adapter!=null)adapter.sourceObserver(observer);}
        Platform(ProxyServer proxy,LimboFactory factory,GatewaySettings settings,BiConsumer<String,Map<String,Object>> observations){
            this.proxy=proxy;this.settings=settings;this.observations=observations;
            waiting=factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END,0,64,0,0,0)).setName("LASLOG confirmation")
                .setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2)
                .setReadTimeout(Math.toIntExact(settings.getLogin().getMaximumWaiting().toMillis()));
        }
        @Override public LoginWaiting getWaiting(){return this;}
        @Override public WaitingEnvironment getEnvironment(){return new WaitingEnvironment(WaitingKind.LIMBO,null);}
        @Override public void register(Object owner,LoginCoordinator core,NativeConnectionLifecycle lifecycle,Executor services,ConfirmationPoller confirmations){
            this.owner=owner;this.core=core;this.confirmations=confirmations;
            if(proxy.getCommandManager().hasCommand("laslog"))throw new IllegalStateException("LASLOG command already owned");
            adapter=new NativeLoginAdapter(proxy,core,event->{
                int protocol=event.getConnection().getProtocolVersion().getProtocol();
                // P does not expose original modern login UUID provenance. Never guess ABSENT.
                if(protocol!=758)throw new LoginFailure("UNVERIFIED_PROTOCOL_PROVENANCE");
                return new LoginHello(event.getUsername(),protocol,protocol,UuidSource.ABSENT,null);
            },observations,settings.getLogin().getMaximumConnections(),lifecycle,services,settings.getLogin().getServiceTimeout());
            adapter.sourceObserver(sourceObserver);
            proxy.getEventManager().register(owner,this);
            adapter.register(owner);
            proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("laslog").plugin(owner).build(),(SimpleCommand)invocation->{
                if(!(invocation.source() instanceof Player player))return;
                var channel=adapter.find(player);if(channel==null)return;
                String[] args=invocation.arguments();
                channel.getOwner().execute(()->action(channel,args));
            });commandRegistered=true;
        }
        @Subscribe public void registered(PostLoginEvent event){
            var channel=adapter.find(event.getPlayer());if(channel==null || !settings.getAutoEnter())return;
            channel.getOwner().execute(()->core.snapshot(channel).thenAcceptAsync(view->{
                if(view.getPhase()==LoginPhase.IDENTITY_CONFIRMED)core.requestTarget(channel,settings.getInitialTarget());
            },channel.getOwner()));
        }
        @Subscribe public void arrived(ServerConnectedEvent event){
            var channel=adapter.find(event.getPlayer());
            if(channel!=null)observations.accept("BACKEND_ARRIVED",Map.of("handle",channel.getNativeHandle().toString(),"target",event.getServer().getServerInfo().getName()));
        }
        @Override public CompletionStage<Unit> enter(LoginChannel channel){
            if(!channel.isOwnerThread() || !channel.isRegistered())throw new IllegalStateException("Waiting requires registered owner");
            var done=new CompletableFuture<Unit>();
            waiting.spawnPlayer(((NativeLoginAdapter.Channel)channel).player(),new LimboSessionHandler(){
                @Override public void onSpawn(Limbo limbo,LimboPlayer player){
                    player.disableFalling();((NativeLoginAdapter.Channel)channel).waitingExit(player::disconnect);
                    if(!confirmations.track(channel)){done.completeExceptionally(new LoginFailure("CONFIRMATION_CAPACITY"));return;}
                    player.getProxyPlayer().sendMessage(Component.text("请在浏览器确认当前连接。/laslog enter <目标>；/laslog link retry 或 replace"));done.complete(Unit.INSTANCE);
                }
                @Override public void onChat(String message){
                    if(message.equals("/laslog") || message.startsWith("/laslog ")){
                        String[] args=message.length()==7?new String[0]:message.substring(8).trim().split("\\s+");
                        channel.getOwner().execute(()->action((NativeLoginAdapter.Channel)channel,args));
                    }
                }
                @Override public void onDisconnect(){confirmations.untrack(channel);}
            });return done;
        }
        private void action(NativeLoginAdapter.Channel channel,String[] args){
            if(closed || !channel.isActive() || !channel.isRegistered())return;
            CompletionStage<?> result;
            if(args.length==2 && args[0].equals("enter"))result=core.requestTarget(channel,args[1]).thenAcceptAsync(value->{
                observations.accept("DIRECT_ADMISSION_RESULT",Map.of("handle",channel.getNativeHandle().toString(),"disposition",value.getDisposition(),"reason",value.getReasonCode()==null?"NONE":value.getReasonCode()));
                if(!value.getDisposition().equals("CONNECTED"))channel.player().sendMessage(Component.text("目标连接未完成："+value.getDisposition()));
            },channel.getOwner());
            else if(args.length==2 && args[0].equals("link") && args[1].equals("retry"))result=core.retryChallengeDelivery(channel);
            else if(args.length==2 && args[0].equals("link") && args[1].equals("replace"))result=core.replaceChallenge(channel);
            else {channel.player().sendMessage(Component.text("用法：/laslog enter <目标>；/laslog link retry|replace"));return;}
            result.whenCompleteAsync((unused,failure)->{if(failure!=null && channel.isActive())channel.player().sendMessage(Component.text("LASLOG操作未确认，请显式重试或重新检查。"));},channel.getOwner());
        }
        @Override public CompletionStage<Unit> present(LoginChannel channel,ConfirmationLink link){
            if(!channel.isOwnerThread() || !channel.isRegistered())throw new IllegalStateException("Challenge requires registered owner");
            ((NativeLoginAdapter.Channel)channel).player().sendMessage(Component.text("点击确认当前游戏连接").clickEvent(ClickEvent.openUrl(link.getUri().toString())));
            return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
        @Override public CompletionStage<Unit> status(LoginChannel channel,String reason){
            if(!channel.isOwnerThread())throw new IllegalStateException("Status outside native owner");
            ((NativeLoginAdapter.Channel)channel).player().sendMessage(Component.text(reason));return CompletableFuture.completedFuture(Unit.INSTANCE);
        }
        @Override public CompletionStage<Void> drainNativeEnds(){return adapter==null?CompletableFuture.completedFuture(null):adapter.drainNativeEnds();}
        @Override public void close(){
            if(closed)return;closed=true;
            if(owner!=null){proxy.getEventManager().unregisterListener(owner,this);if(adapter!=null)proxy.getEventManager().unregisterListener(owner,adapter);}
            if(commandRegistered)proxy.getCommandManager().unregister("laslog");waiting.dispose();
        }
    }
}
