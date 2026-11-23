package com.velocitypowered.proxy.connection.client;

import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import java.util.concurrent.CompletionStage;

/** Private SPI of the exact source-pinned candidate, not a public Velocity SPI. */
public interface W08TransferGate {
  record InitialRoute(RegisteredServer server, boolean waiting) { }
  record Attempt(ConnectedPlayer player, ConnectionRequestBuilder request,
      RegisteredServer original, VelocityRegisteredServer target, boolean dedicatedWaiting) { }

  interface Admission {
    /** Called once on the exact physical owner immediately before bootstrap. */
    boolean claim();

    /** The exact original request was cancelled before any socket was opened. */
    void cancelled();

    /** The original native connection has settled (success means the exact backend joined). */
    void settled(VelocityServerConnection backend, boolean arrived);
  }

  /** Preserve the already selected native route across virtual waiting, or choose dedicated waiting. */
  CompletionStage<InitialRoute> initialRoute(ConnectedPlayer player, RegisteredServer selected);
  void initialCancelled(ConnectedPlayer player, InitialRoute route);

  /** An absent authorization or failed stage denies this immutable final request. */
  CompletionStage<Admission> authorize(Attempt attempt);

  static void register(VelocityServer server, Object owner, W08TransferGate gate) {
    W08TransferRegistration.register(server, owner, gate);
  }

  static void unregister(VelocityServer server, W08TransferGate gate) {
    W08TransferRegistration.unregister(server, gate);
  }
}

final class W08TransferRegistration {
  private record Registration(VelocityServer server, W08TransferGate gate) { }
  private static volatile Registration registration;

  static synchronized void register(VelocityServer server, Object owner, W08TransferGate gate) {
    String plugin = server.getPluginManager().fromInstance(owner).orElseThrow()
        .getDescription().getId();
    if (!"lasvcplugin".equals(plugin) || registration != null) {
      throw new IllegalStateException("Native transfer owner unavailable");
    }
    registration = new Registration(server, java.util.Objects.requireNonNull(gate));
  }

  static synchronized void unregister(VelocityServer server, W08TransferGate gate) {
    if (gate == forServer(server)) {
      registration = null;
    }
  }

  static W08TransferGate forServer(VelocityServer server) {
    Registration current = registration;
    return current != null && current.server() == server ? current.gate() : null;
  }
}
