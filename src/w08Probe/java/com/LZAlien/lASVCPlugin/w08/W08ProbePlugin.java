package com.LZAlien.lASVCPlugin.w08;

import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.util.GameProfile;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/** THROWAWAY synthetic provider in a separate artifact. All Player logins are refused. */
public final class W08ProbePlugin {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Gson gson = new Gson();
    private final AttemptObservations<InboundConnection> attempts =
            new AttemptObservations<>(128, Duration.ofSeconds(3));
    private ScheduledTask monitor;
    private final boolean correlation = Boolean.getBoolean("las.w08.correlation");
    private final ProfileIdentityLinks links = new ProfileIdentityLinks(128, Duration.ofSeconds(3));

    @Inject
    public W08ProbePlugin(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.probe")) throw new IllegalStateException("W08 isolated harness required");
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe
    public void initialize(ProxyInitializeEvent event) {
        emit("INVENTORY", "plugins", proxy.getPluginManager().getPlugins().stream()
                .map(plugin -> plugin.getDescription().getId()).sorted().toList());
        monitor = proxy.getScheduler().buildTask(this, () -> attempts.sweep(System.nanoTime(), InboundConnection::isActive)
                .forEach(end -> {
                    links.end(end.attemptId());
                    emit("END", "attemptId", end.attemptId(), "observation", end.observation());
                }))
                .repeat(Duration.ofMillis(100)).schedule();
    }

    @Subscribe(order = PostOrder.FIRST)
    public void preLogin(PreLoginEvent event) {
        if (!event.getResult().isAllowed()) return;
        if (!event.getUsername().matches("W08[A-Za-z0-9_]{1,13}")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("Synthetic W08 only")));
            return;
        }
        long now = System.nanoTime();
        UUID id = attempts.begin(event.getConnection(), now);
        if (id == null) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("Probe capacity")));
            return;
        }
        if (correlation) links.begin(id, now);
        // Fixture-only selection by synthetic name, never presented as the proposed routing algorithm.
        boolean offline = event.getUsername().startsWith("W08Off") || event.getUsername().equals("W08Rewrite");
        event.setResult(offline ? PreLoginEvent.PreLoginComponentResult.forceOfflineMode()
                : PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
        emit("PRE_LOGIN", "attemptId", id, "name", event.getUsername(),
                "protocol", event.getConnection().getProtocolVersion().getProtocol(),
                "declaredUuid", event.getUniqueId(), "fixtureMode", offline ? "OFFLINE" : "ONLINE");
    }

    @Subscribe(order = PostOrder.FIRST)
    public void originalProfile(GameProfileRequestEvent event) {
        emit("PROFILE_ORIGINAL", "attemptId", attempts.profile(event.getConnection()),
                "connectionClass", event.getConnection().getClass().getSimpleName(),
                "name", event.getOriginalProfile().getName(), "uuid", event.getOriginalProfile().getId(),
                "online", event.isOnlineMode());
        observeProfile("ORIGINAL", event);
    }

    @Subscribe
    public void syntheticRewrite(GameProfileRequestEvent event) {
        if (event.getUsername().equals("W08Rewrite")) {
            event.setGameProfile(new GameProfile(UUID.fromString("00000000-0000-4000-8000-000000000008"),
                    event.getUsername(), java.util.List.of()));
        }
        if (correlation && event.getUsername().equals("W08OffClone")) {
            event.setGameProfile(copy(event.getGameProfile()));
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void finalProfile(GameProfileRequestEvent event) {
        emit("PROFILE_LAST", "attemptId", attempts.id(event.getConnection()),
                "connectionClass", event.getConnection().getClass().getSimpleName(),
                "name", event.getGameProfile().getName(), "uuid", event.getGameProfile().getId(),
                "rewritten", !event.getOriginalProfile().equals(event.getGameProfile()));
        observeProfile("LAST", event);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void lateClone(GameProfileRequestEvent event) {
        if (correlation && event.getUsername().equals("W08OffLate")) {
            event.setGameProfile(copy(event.getGameProfile()));
            emit("CORRELATION_LATE_CLONE", "name", event.getUsername());
        }
    }

    @Subscribe(order = PostOrder.FIRST)
    public void permissions(PermissionsSetupEvent event) {
        if (event.getSubject() instanceof Player player) observePlayer("PERMISSIONS", player);
    }

    @Subscribe(order = PostOrder.LAST)
    public void replacePlayerProfile(PermissionsSetupEvent event) {
        if (correlation && event.getSubject() instanceof Player player && player.getUsername().equals("W08OffSetter")) {
            player.setGameProfileProperties(player.getGameProfileProperties());
            emit("CORRELATION_PLAYER_CLONE", "name", player.getUsername());
        }
    }

    @Subscribe(order = PostOrder.FIRST)
    public EventTask holdTwin(LoginEvent event) {
        if (!correlation || !event.getPlayer().getUsername().equals("W08OffTwin")) return null;
        observePlayer("TWIN_HOLD", event.getPlayer());
        var complete = new java.util.concurrent.CompletableFuture<Void>();
        proxy.getScheduler().buildTask(this, () -> complete.complete(null)).delay(Duration.ofMillis(800)).schedule();
        return EventTask.resumeWhenComplete(complete);
    }

    private static GameProfile copy(GameProfile profile) {
        return new GameProfile(profile.getId(), profile.getName(), profile.getProperties());
    }

    public void observeProfile(String stage, GameProfileRequestEvent event) {
        if (!correlation) return;
        var link = links.profile(attempts.id(event.getConnection()), event.getOriginalProfile(), event.getGameProfile(), System.nanoTime());
        emit("PROFILE_LINK", "stage", stage, "name", event.getUsername(), "attemptId", link.attemptId(),
                "source", link.source(), "connectionClass", event.getConnection().getClass().getSimpleName(),
                "sameOriginalAndResult", event.getOriginalProfile() == event.getGameProfile());
    }

    public void observePlayer(String stage, Player player) {
        if (!correlation) return;
        var link = links.player(player, player.getGameProfile(), System.nanoTime());
        emit("PLAYER_LINK", "stage", stage, "name", player.getUsername(), "attemptId", link.attemptId(),
                "source", link.source(), "sameProfileObject", link.sameProfileObject());
    }

    @Subscribe(order = PostOrder.LAST)
    public void login(LoginEvent event) {
        observePlayer("LOGIN", event.getPlayer());
        emit("LOGIN", "name", event.getPlayer().getUsername(), "uuid", event.getPlayer().getUniqueId(),
                "online", event.getPlayer().isOnlineMode(), "sameTrackedInboundObject", attempts.id(event.getPlayer()) != null);
        event.setResult(ResultedEvent.ComponentResult.denied(Component.text("W08 observation complete; no gameplay")));
    }

    @Subscribe
    public void disconnect(DisconnectEvent event) {
        observePlayer("DISCONNECT", event.getPlayer());
        emit("PLAYER_DISCONNECT", "name", event.getPlayer().getUsername(), "status", event.getLoginStatus().name());
    }

    @Subscribe
    public void shutdown(ProxyShutdownEvent event) {
        if (monitor != null) monitor.cancel();
        attempts.shutdown().forEach(end -> {
            links.end(end.attemptId());
            emit("END", "attemptId", end.attemptId(), "observation", end.observation());
        });
    }

    private void emit(String kind, Object... pairs) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("kind", kind);
        for (int i = 0; i < pairs.length; i += 2) record.put((String) pairs[i], pairs[i + 1]);
        logger.info("W08 {}", gson.toJson(record));
    }
}
