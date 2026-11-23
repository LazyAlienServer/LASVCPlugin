package com.LZAlien.lASVCPlugin.provider.velocityp;

import com.LZAlien.lASVCPlugin.gateway.login.LoginFailure;
import com.LZAlien.lASVCPlugin.gateway.runtime.GatewaySettings;
import com.LZAlien.lASVCPlugin.w08login.NativeLoginAdapter.Channel;
import com.velocitypowered.api.command.Command;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.client.InitialConnectSessionHandler;
import com.velocitypowered.proxy.protocol.StateRegistry;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;
import kotlin.Unit;
import net.elytrium.limboapi.LimboAPI;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.player.GameMode;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.elytrium.limboapi.server.LimboSessionHandlerImpl;

/** Kept separate so an external waiting deployment never resolves LimboAPI classes. */
final class VirtualWaiting implements AutoCloseable {
    private final Limbo waiting;
    private final LimboAPI limboApi;
    private final Map<Channel, Session> sessions = new ConcurrentHashMap<>();

    private static final class Session {
        final MinecraftSessionHandler previous;
        LimboPlayer player;
        MinecraftSessionHandler handler;
        boolean releasing;

        Session(MinecraftSessionHandler previous) { this.previous = previous; }
    }

    VirtualWaiting(ProxyServer proxy, GatewaySettings settings) {
        Object instance = proxy.getPluginManager().getPlugin("limboapi")
            .orElseThrow(() -> new IllegalStateException("LimboAPI required when waiting-server is omitted"))
            .getInstance().orElseThrow();
        VelocityPProvider.verifyArtifact(instance.getClass(), VelocityPProvider.LIMBO_SHA);
        limboApi = (LimboAPI)instance;
        waiting = limboApi.createLimbo(limboApi.createVirtualWorld(Dimension.THE_END, 0, 64, 0, 0, 0))
            .setName("LASLOG confirmation").setGameMode(GameMode.ADVENTURE).setViewDistance(2).setSimulationDistance(2)
            .setReadTimeout(Math.toIntExact(settings.getLogin().getMaximumWaiting().toMillis()));
    }

    void register(CommandMeta meta, Command command) { waiting.registerCommand(meta, command); }

    void enter(Channel channel, CompletableFuture<Unit> entered, Consumer<String[]> action) {
        var connection = channel.player().getConnection();
        var previous = connection.getActiveSessionHandler();
        if (!(previous instanceof InitialConnectSessionHandler) || connection.getState() != StateRegistry.PLAY
                || channel.currentBackend() != null || limboApi.hasLoginQueue(channel.player())) {
            throw new LoginFailure("INITIAL_HANDLER_UNAVAILABLE");
        }
        var session = new Session(previous);
        if (sessions.putIfAbsent(channel, session) != null) throw new LoginFailure("WAITING_ALREADY_ENTERED");
        waiting.spawnPlayer(channel.player(), new LimboSessionHandler() {
            @Override public void onSpawn(Limbo limbo, LimboPlayer player) {
                if (!channel.isOwnerThread() || !channel.isActive() || !channel.isRegistered()
                        || sessions.get(channel) != session || player.getProxyPlayer() != channel.player()) {
                    entered.completeExceptionally(new LoginFailure("WAITING_OWNER_UNAVAILABLE"));
                    return;
                }
                session.handler = connection.getActiveSessionHandler();
                session.player = player;
                player.disableFalling();
                entered.complete(Unit.INSTANCE);
            }

            @Override public void onChat(String message) {
                if (message.equals("/laslog") || message.startsWith("/laslog ")) {
                    action.accept(message.length() == 7 ? new String[0] : message.substring(8).trim().split("\\s+"));
                }
            }
        });
    }

    CompletionStage<Unit> release(Channel channel) {
        var session = sessions.get(channel);
        var connection = channel.player().getConnection();
        if (!channel.isOwnerThread() || !channel.isActive() || !channel.isRegistered()
                || session == null || session.releasing || session.player == null
                || connection.getActiveSessionHandler() != session.handler || channel.currentBackend() != null
                || limboApi.hasLoginQueue(channel.player()) || !(session.handler instanceof LimboSessionHandlerImpl handler)
                || handler.getPreviousServer() != null) {
            return CompletableFuture.failedFuture(new LoginFailure("WAITING_OWNER_UNAVAILABLE"));
        }
        session.releasing = true;
        session.player.disconnect();
        var restored = new CompletableFuture<Unit>();
        // On 758 the targetless Limbo exit releases its session and queues re-registering the raw
        // PLAY handler, but (unlike a target-directed exit) does not restore the active registry or
        // detach its packet pipeline. Complete that restoration before unblocking PostLogin.
        connection.eventLoop().execute(() -> connection.eventLoop().execute(() -> {
            try {
                if (!channel.isActive() || !channel.isRegistered() || sessions.get(channel) != session
                        || channel.currentBackend() != null || connection.getSessionHandlerForRegistry(StateRegistry.PLAY) != session.previous
                        || (connection.getActiveSessionHandler() != session.handler && connection.getActiveSessionHandler() != session.previous)) {
                    throw new LoginFailure("INITIAL_HANDLER_NOT_RESTORED");
                }
                var pipeline = connection.getChannel().pipeline();
                limboApi.deject3rdParty(pipeline);
                limboApi.fixCompressor(pipeline, connection.getProtocolVersion());
                limboApi.setActiveSessionHandler(connection, StateRegistry.PLAY, session.previous);
                if (!channel.isActive() || connection.getActiveSessionHandler() != session.previous
                        || connection.getState() != StateRegistry.PLAY) throw new LoginFailure("INITIAL_HANDLER_NOT_RESTORED");
                restored.complete(Unit.INSTANCE);
            } catch (RuntimeException failure) {
                restored.completeExceptionally(failure);
            }
        }));
        return restored;
    }

    void clear(Channel channel) { sessions.remove(channel); }

    @Override public void close() { waiting.dispose(); }
}
