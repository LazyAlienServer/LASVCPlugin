package com.LZAlien.lASVCPlugin.w08limbo;

import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.LZAlien.lASVCPlugin.w08.W08ProbePlugin;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent;
import net.elytrium.limboapi.api.player.GameMode;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/** THROWAWAY public-API probe; uses no human identity, challenge, service credentials or gameplay. */
public final class W08LimboProbePlugin {
    private final ProxyServer proxy;
    private final Logger logger;
    private Limbo waiting;

    @Inject public W08LimboProbePlugin(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.probe")) throw new IllegalStateException("Isolated W08 only");
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        LimboFactory factory = (LimboFactory) proxy.getPluginManager().getPlugin("limboapi").orElseThrow()
                .getInstance().orElseThrow();
        waiting = factory.createLimbo(factory.createVirtualWorld(Dimension.THE_END, 0, 64, 0, 0, 0))
                .setName("W08 synthetic waiting").setGameMode(GameMode.ADVENTURE)
                .setViewDistance(2).setSimulationDistance(2).setReadTimeout(5000);
    }

    @Subscribe(order = PostOrder.LAST) public void register(LoginLimboRegisterEvent event) {
        if (Boolean.getBoolean("las.w08.correlation")) {
            ((W08ProbePlugin) proxy.getPluginManager().getPlugin("las-w08-probe").orElseThrow()
                    .getInstance().orElseThrow()).observePlayer("LIMBO_REGISTER", event.getPlayer());
        }
        String name = event.getPlayer().getUsername();
        if (!name.equals("W08OffLimbo") && !(Boolean.getBoolean("las.w08.correlation") &&
                (name.equals("W08OffClose") || name.equals("W08OffDelay")))) return;
        logger.info("W08 {\"kind\":\"LIMBO_REGISTER\",\"name\":\"{}\"}", name);
        event.addOnJoinCallback(() -> waiting.spawnPlayer(event.getPlayer(), new LimboSessionHandler() {
            private LimboPlayer player;
            private final AtomicBoolean released = new AtomicBoolean();

            @Override public void onSpawn(Limbo limbo, LimboPlayer joined) {
                player = joined;
                joined.disableFalling();
                logger.info("W08 {\"kind\":\"LIMBO_ENTER\",\"name\":\"{}\"}", name);
                joined.getProxyPlayer().sendMessage(Component.text("W08 synthetic waiting; send w08-release"));
            }

            @Override public void onChat(String message) {
                if (message.equals("w08-release") && player != null && released.compareAndSet(false, true)) {
                    Runnable release = () -> {
                        logger.info("W08 {\"kind\":\"LIMBO_RELEASE\",\"name\":\"{}\"}", name);
                        player.disconnect(); // Advances this login queue, never a LASLOG admission.
                    };
                    if (name.equals("W08OffDelay")) {
                        proxy.getScheduler().buildTask(W08LimboProbePlugin.this, release).delay(Duration.ofMillis(3400)).schedule();
                    } else release.run();
                }
            }

            @Override public void onDisconnect() {
                logger.info("W08 {\"kind\":\"LIMBO_EXIT\",\"name\":\"{}\"}", name);
            }
        }));
    }

    @Subscribe(priority = Short.MAX_VALUE) public void cloneBeforeRegistration(LoginLimboRegisterEvent event) {
        if (Boolean.getBoolean("las.w08.correlation") && event.getPlayer().getUsername().equals("W08OffRegClone")) {
            event.getPlayer().setGameProfileProperties(event.getPlayer().getGameProfileProperties());
            logger.info("W08 {\"kind\":\"CORRELATION_PRE_REGISTER_CLONE\",\"name\":\"W08OffRegClone\"}");
        }
    }

    @Subscribe(order = PostOrder.LAST) public void profile(GameProfileRequestEvent event) {
        if (Boolean.getBoolean("las.w08.correlation")) {
            ((W08ProbePlugin) proxy.getPluginManager().getPlugin("las-w08-probe").orElseThrow()
                    .getInstance().orElseThrow()).observeProfile("LIMBO_POST", event);
        }
    }

    @Subscribe(order = PostOrder.LAST) public void noBackend(ServerPreConnectEvent event) {
        logger.info("W08 {\"kind\":\"UNEXPECTED_BACKEND_ATTEMPT\"}");
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        event.getPlayer().disconnect(Component.text("W08 never permits backend entry"));
    }

    @Subscribe public void shutdown(ProxyShutdownEvent event) {
        if (waiting != null) waiting.dispose();
    }
}
