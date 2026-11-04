// THROWAWAY W08-F observer and adversarial fixture: never a business authorization provider.
package com.las.w08native;

import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.event.ResultedEvent;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

public final class W08NativeObserver {
    private final Logger logger;
    private final ProxyServer proxy;
    private final Gson gson = new Gson();
    @Inject public W08NativeObserver(Logger logger, ProxyServer proxy) {
        if (!Boolean.getBoolean("las.w08.native.lifecycle")) throw new IllegalStateException("W08-F only");
        this.logger = logger; this.proxy = proxy;
    }
    @Subscribe(priority = Short.MIN_VALUE) public void pre(PreLoginEvent event) { observe("PRE", event.getUsername(), event.getConnection()); }
    @Subscribe(priority = Short.MAX_VALUE) public void profile(GameProfileRequestEvent event) { observe("PROFILE", event.getUsername(), event.getConnection()); }
    @Subscribe(priority = Short.MAX_VALUE) public void permissions(PermissionsSetupEvent event) {
        if (event.getSubject() instanceof Player player) observe("PERMISSIONS", player.getUsername(), player);
    }
    @Subscribe(priority = Short.MIN_VALUE) public void mutation(GameProfileRequestEvent event) {
        if (event.getUsername().equals("W08OffGuard") || event.getUsername().equals("W08GuardOn")) {
            event.setGameProfile(event.getGameProfile().withId(UUID.fromString("00000000-0000-4000-8000-00000000000f")));
        }
        if (event.getUsername().equals("W08OffName")) event.setGameProfile(event.getGameProfile().withName("W08OffOther"));
        if (event.getUsername().equals("W08OffOkay")) event.setGameProfile(event.getGameProfile().withProperties(event.getGameProfile().getProperties()));
    }
    @Subscribe(priority = Short.MIN_VALUE) public void login(LoginEvent event) {
        var player = event.getPlayer();
        observe("LOGIN", player.getUsername(), player);
        var snapshot = player.w08NativeSnapshot();
        if (snapshot != null && java.util.Set.of("W08OffGuard", "W08GuardOn", "W08OffName", "W08OffOkay").contains(snapshot.originalName())) {
            // Test-only override of the base probe denial: native registration guard must now do real work.
            event.setResult(ResultedEvent.ComponentResult.allowed());
        }
    }
    @Subscribe(priority = Short.MIN_VALUE) public void noBackend(ServerPreConnectEvent event) {
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", "TARGET_REFUSED"); record.put("snapshot", event.getPlayer().w08NativeSnapshot());
        logger.info("W08_NATIVE {}", gson.toJson(record));
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        event.getPlayer().disconnect(Component.text("W08 final target refused"));
    }
    @Subscribe public EventTask nativeEvent(W08NativeObservationEvent event) {
        String mode = System.getProperty("las.w08.observer.mode", "normal");
        if (mode.equals("stalled")) {
            logger.info("W08_NATIVE {\"kind\":\"OBSERVER_STALLED\"}");
            return EventTask.resumeWhenComplete(new CompletableFuture<Void>());
        }
        var done = new CompletableFuture<Void>();
        Runnable complete = () -> {
            var record = new LinkedHashMap<String, Object>();
            record.put("kind", event.kind()); record.put("snapshot", event.snapshot()); record.put("closeCause", event.closeCause());
            logger.info("W08_NATIVE {}", gson.toJson(record));
            done.complete(null);
        };
        if (mode.equals("slow")) proxy.getScheduler().buildTask(this, complete).delay(Duration.ofMillis(100)).schedule();
        else complete.run();
        return EventTask.resumeWhenComplete(done);
    }
    private void observe(String stage, String name, InboundConnection connection) {
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", "ACCESSOR"); record.put("stage", stage); record.put("name", name);
        record.put("snapshot", connection.w08NativeSnapshot());
        if (connection instanceof Player player) { record.put("finalUuid", player.getUniqueId()); record.put("finalName", player.getUsername()); }
        logger.info("W08_NATIVE {}", gson.toJson(record));
    }
}
