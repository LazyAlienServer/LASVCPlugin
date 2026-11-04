// THROWAWAY W08-F native state: preserves auth facts separately from delivery and identity refusal.
package com.velocitypowered.proxy.connection;

import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.proxy.W08NativeSnapshot;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class W08NativeObservation {
    private final MinecraftConnection connection;
    private volatile W08NativeSnapshot snapshot = new W08NativeSnapshot(UUID.randomUUID(), 0, "PENDING", null, null, false, false);
    private String closeCause = "UNKNOWN";
    private boolean observedLogin;
    private final CompletableFuture<Void> closedFact = new CompletableFuture<>();

    public W08NativeObservation(MinecraftConnection connection) {
        if (!Boolean.getBoolean("las.w08.native.lifecycle")) throw new IllegalStateException("W08-F only");
        this.connection = connection;
    }
    public W08NativeSnapshot snapshot() { return snapshot; }
    public void login() {
        requireLoop();
        if (observedLogin) return;
        observedLogin = true;
        if (!connection.server.w08Delivery.track(this)) {
            cause("OBSERVER_UNAVAILABLE");
            connection.close(false);
        }
    }
    public void cause(String cause) {
        if (!connection.eventLoop().inEventLoop()) {
            connection.eventLoop().execute(() -> cause(cause));
        } else closeCause = cause;
    }
    public void result(String outcome, GameProfile profile, boolean online) {
        requireLoop();
        if (snapshot.closed() || !snapshot.outcome().equals("PENDING") || connection.isClosed()) return;
        snapshot = new W08NativeSnapshot(snapshot.handle(), snapshot.sequence() + 1, outcome,
                profile == null ? null : profile.getId(), profile == null ? null : profile.getName(), online, false);
        if (!connection.server.w08Delivery.offer(new W08NativeObservationEvent("RESULT", snapshot, null))) {
            cause("OBSERVER_UNAVAILABLE"); connection.close(false);
        }
    }
    public void closed() {
        requireLoop();
        if (!observedLogin || snapshot.closed()) return;
        snapshot = new W08NativeSnapshot(snapshot.handle(), snapshot.sequence() + 1, snapshot.outcome(),
                snapshot.originalUuid(), snapshot.originalName(), snapshot.online(), true);
        connection.server.w08Delivery.offer(new W08NativeObservationEvent("CLOSED", snapshot, closeCause));
        connection.server.w08Delivery.untrack(this);
        closedFact.complete(null);
    }
    public CompletableFuture<Void> shutdownClose() {
        connection.eventLoop().execute(() -> {
            cause("PROXY_SHUTDOWN");
            connection.getChannel().close();
        });
        return closedFact;
    }
    public boolean allowRegistration(ConnectedPlayer player) {
        requireLoop();
        String refusal = !connection.server.w08Delivery.healthy() ? "OBSERVER_UNAVAILABLE" :
                snapshot.closed() || connection.isClosed() ? "CONNECTION_CLOSED" :
                !(snapshot.outcome().equals("SESSION_VERIFIED") || snapshot.outcome().equals("OFFLINE_ESTABLISHED")) ? "NATIVE_EVIDENCE_MISSING" :
                !Objects.equals(snapshot.originalUuid(), player.getUniqueId()) ||
                !Objects.equals(snapshot.originalName(), player.getUsername()) || snapshot.online() != player.isOnlineMode()
                        ? "IDENTITY_MISMATCH" : null;
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", "REGISTRATION_GUARD");
        record.put("handle", snapshot.handle());
        record.put("allowed", refusal == null);
        record.put("reason", refusal);
        record.put("nativeOutcome", snapshot.outcome());
        System.out.println("W08_GUARD " + connection.server.GENERAL_GSON.toJson(record));
        return refusal == null;
    }
    private void requireLoop() {
        if (!connection.eventLoop().inEventLoop()) throw new IllegalStateException("W08 native state outside event loop");
    }
}
