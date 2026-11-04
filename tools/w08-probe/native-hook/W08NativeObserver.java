// THROWAWAY W08-E observer; loaded only by the synthetic loopback runner.
package com.las.w08native;

import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import org.slf4j.Logger;

public final class W08NativeObserver {
    private final Logger logger;
    private final Gson gson = new Gson();
    private final IdentityHashMap<InboundConnection, String> inbound = new IdentityHashMap<>();

    @Inject public W08NativeObserver(Logger logger) {
        if (!Boolean.getBoolean("las.w08.native")) throw new IllegalStateException("W08 native prototype only");
        this.logger = logger;
    }

    @Subscribe(priority = Short.MIN_VALUE) public void pre(PreLoginEvent event) {
        synchronized (inbound) {
            if (inbound.size() >= 128) throw new IllegalStateException("W08 observer fixture capacity exceeded");
            inbound.put(event.getConnection(), event.getUsername());
        }
        observe("PRE", event.getUsername(), event.getConnection());
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        logger.warn("W08-E THROWAWAY native source overlay: experimental API, no production/provider acceptance");
    }

    @Subscribe(priority = Short.MAX_VALUE) public void profile(GameProfileRequestEvent event) {
        observe("PROFILE", event.getUsername(), event.getConnection());
    }

    @Subscribe(priority = Short.MAX_VALUE) public void permissions(PermissionsSetupEvent event) {
        if (event.getSubject() instanceof Player player) observe("PERMISSIONS", player.getUsername(), player);
    }

    @Subscribe(priority = Short.MIN_VALUE) public void login(LoginEvent event) {
        observe("LOGIN", event.getPlayer().getUsername(), event.getPlayer());
    }

    @Subscribe public void nativeEvent(W08NativeObservationEvent event) {
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", event.kind());
        record.put("snapshot", event.snapshot());
        record.put("closeCause", event.closeCause());
        logger.info("W08_NATIVE {}", gson.toJson(record));
        if (event.kind().equals("CLOSED")) synchronized (inbound) {
            inbound.keySet().removeIf(connection -> connection.w08NativeSnapshot().handle().equals(event.snapshot().handle()));
        }
    }

    @Subscribe public void shutdown(ProxyShutdownEvent event) {
        synchronized (inbound) {
            inbound.forEach((connection, name) -> observe("SHUTDOWN_SNAPSHOT", name, connection));
            inbound.clear();
        }
    }

    private void observe(String stage, String name, InboundConnection connection) {
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", "ACCESSOR");
        record.put("stage", stage);
        record.put("name", name);
        record.put("snapshot", connection.w08NativeSnapshot());
        if (connection instanceof Player player) {
            record.put("finalUuid", player.getUniqueId());
            record.put("finalName", player.getUsername());
        }
        logger.info("W08_NATIVE {}", gson.toJson(record));
    }
}
