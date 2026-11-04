package com.LZAlien.lASVCPlugin.w08papergateway;

import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/** Disposable fixed-target fixture. Not the production listener, routing or LASLOG permission. */
public final class PaperGatewayProbe {
    private final ProxyServer proxy;
    private final Logger logger;

    @Inject public PaperGatewayProbe(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.paper.gateway")) throw new IllegalStateException("Isolated W08 only");
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("w08status").plugin(this).build(),
                (SimpleCommand) invocation -> {
                    if (invocation.source() instanceof Player player) {
                        String current = player.getCurrentServer().map(server -> server.getServerInfo().getName()).orElse("none");
                        logger.info("W08_GATEWAY_STATUS name={} current={}", player.getUsername(), current);
                        player.sendMessage(Component.text("W08_STATUS target=" + current));
                    }
                });
    }

    @Subscribe(order = PostOrder.LAST) public void login(PreLoginEvent event) {
        if (!event.getResult().isAllowed()) return;
        if (!event.getUsername().startsWith("W08Paper")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W08 synthetic only")));
            return;
        }
        event.setResult(PreLoginEvent.PreLoginComponentResult.forceOfflineMode());
        logger.info("W08_GATEWAY_PRE name={} protocol={} declaredUuid={}", event.getUsername(),
                event.getConnection().getProtocolVersion().getProtocol(), event.getUniqueId());
    }

    @Subscribe(order = PostOrder.LAST) public void initial(PlayerChooseInitialServerEvent event) {
        event.setInitialServer(proxy.getServer("w08-waiting").orElseThrow());
    }

    @Subscribe(order = PostOrder.LAST) public void check(ServerPreConnectEvent event) {
        var target = event.getResult().getServer().orElse(null);
        if (target == null || !event.getResult().isAllowed()) return;
        String name = target.getServerInfo().getName();
        if (name.equals("w08-waiting")) {
            logger.info("W08_GATEWAY_WAIT name={}", event.getPlayer().getUsername());
        } else {
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
            logger.info("W08_GATEWAY_DENY name={} target={} previous={}", event.getPlayer().getUsername(), name,
                    event.getPreviousServer() == null ? "none" : event.getPreviousServer().getServerInfo().getName());
            event.getPlayer().sendMessage(Component.text("W08_TARGET_DENIED target=" + name));
        }
    }

    @Subscribe public void connected(ServerConnectedEvent event) {
        logger.info("W08_GATEWAY_CONNECTED name={} uuid={} target={}", event.getPlayer().getUsername(),
                event.getPlayer().getUniqueId(), event.getServer().getServerInfo().getName());
        event.getPlayer().sendMessage(Component.text("W08_WAITING_READY"));
    }
}
