// THROWAWAY W08-E native state; no authentication, routing, retries or business writes.
package com.velocitypowered.proxy.connection;

import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.proxy.W08NativeSnapshot;
import com.velocitypowered.api.util.GameProfile;
import java.util.UUID;

public final class W08NativeObservation {
    private final MinecraftConnection connection;
    private volatile W08NativeSnapshot snapshot = new W08NativeSnapshot(
            UUID.randomUUID(), 0, "PENDING", null, null, false, false);
    private String closeCause = "UNKNOWN";
    private boolean observedLogin;

    public W08NativeObservation(MinecraftConnection connection) {
        if (!Boolean.getBoolean("las.w08.native")) throw new IllegalStateException("W08 native prototype only");
        this.connection = connection;
    }

    public W08NativeSnapshot snapshot() { return snapshot; }

    public void login() { observedLogin = true; }

    public void cause(String cause) { closeCause = cause; }

    public void result(String outcome, GameProfile profile, boolean online) {
        if (!connection.eventLoop().inEventLoop()) throw new IllegalStateException("Native result outside event loop");
        if (snapshot.closed() || !snapshot.outcome().equals("PENDING") || connection.isClosed()) return;
        observedLogin = true;
        snapshot = new W08NativeSnapshot(snapshot.handle(), snapshot.sequence() + 1, outcome,
                profile == null ? null : profile.getId(), profile == null ? null : profile.getName(), online, false);
        connection.server.getEventManager().fireAndForget(new W08NativeObservationEvent("RESULT", snapshot, null));
    }

    public void closed() {
        if (!observedLogin || snapshot.closed()) return;
        snapshot = new W08NativeSnapshot(snapshot.handle(), snapshot.sequence() + 1, snapshot.outcome(),
                snapshot.originalUuid(), snapshot.originalName(), snapshot.online(), true);
        connection.server.getEventManager().fireAndForget(new W08NativeObservationEvent("CLOSED", snapshot, closeCause));
    }
}
