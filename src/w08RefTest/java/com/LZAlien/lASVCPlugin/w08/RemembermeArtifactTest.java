package com.LZAlien.lASVCPlugin.w08;

import static org.junit.jupiter.api.Assertions.*;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.scheduler.Scheduler;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** Executes the supplied binary, not a source reimplementation or authentication fixture. */
class RemembermeArtifactTest {
    @TempDir Path directory;
    private URLClassLoader loader;
    private Object plugin;
    private Class<?> type;
    private RegisteredServer waiting;
    private RegisteredServer game;
    private final UUID playerId = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private final AtomicInteger scheduled = new AtomicInteger();

    @BeforeEach void loadExactArtifact() throws Exception {
        Path jar = Path.of(System.getProperty("las.w08.ref.dir"), "Rememberme-1.1.jar");
        assertEquals("4def920b110405a1ae96a8ea6f9fc81da786194967c3a488c4f8484a47787e57",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))));
        loader = new URLClassLoader(new java.net.URL[]{jar.toUri().toURL()}, getClass().getClassLoader());
        type = loader.loadClass("com.rakku212.rememberme.Rememberme");
        waiting = backend("waiting");
        game = backend("game-b");
        Map<String, RegisteredServer> servers = Map.of("waiting", waiting, "game-b", game);
        Scheduler scheduler = fixture(Scheduler.class, (method, args) -> {
            if (!method.equals("buildTask")) throw new AssertionError(method);
            Runnable task = (Runnable) args[1];
            return fixture(Scheduler.TaskBuilder.class, (called, ignored) -> {
                if (!called.equals("schedule")) throw new AssertionError(called);
                scheduled.incrementAndGet();
                task.run();
                return null;
            });
        });
        ProxyServer proxy = fixture(ProxyServer.class, (method, args) -> switch (method) {
            case "getScheduler" -> scheduler;
            case "getServer" -> Optional.ofNullable(servers.get((String) args[0]));
            default -> throw new AssertionError(method);
        });
        plugin = type.getConstructor(ProxyServer.class, Path.class).newInstance(proxy, directory);
        var logger = type.getDeclaredField("logger");
        logger.setAccessible(true);
        logger.set(plugin, LoggerFactory.getLogger("Rememberme-reference-test"));
    }

    @AfterEach void closeLoader() throws Exception {
        if (loader != null) loader.close();
    }

    @Test void missingRecordPreservesWaitingAndResumesOnce() throws Exception {
        var event = choose(playerId);
        assertSame(waiting, event.getInitialServer().orElseThrow());
        assertEquals(1, scheduled.get());
    }

    @Test void storedGameplayTargetOverridesInitialWaitingSelection() throws Exception {
        Files.writeString(record(playerId), "game-b\n");
        assertSame(game, choose(playerId).getInitialServer().orElseThrow());
    }

    @Test void emptyLobbyAndUnknownServerRecordsPreserveOriginalTarget() throws Exception {
        for (String target : new String[]{"", " \n", "lobby", "not-registered"}) {
            Files.writeString(record(playerId), target);
            assertSame(waiting, choose(playerId).getInitialServer().orElseThrow());
        }
    }

    @Test void lastServerRecordIsScopedToActualPlayerUuid() throws Exception {
        Files.writeString(record(playerId), "game-b");
        assertSame(waiting, choose(UUID.randomUUID()).getInitialServer().orElseThrow());
        assertSame(game, choose(playerId).getInitialServer().orElseThrow());
    }

    @Test void disconnectPersistsLastServerAndNextSelectionRestoresIt() throws Exception {
        type.getMethod("onDisconnect", DisconnectEvent.class).invoke(plugin,
                new DisconnectEvent(player(playerId, game), DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        assertEquals("game-b", Files.readString(record(playerId)));
        assertSame(game, choose(playerId).getInitialServer().orElseThrow());
    }

    @Test void noCurrentServerDoesNotWriteAndReadFailureStillResumesOnce() throws Exception {
        type.getMethod("onDisconnect", DisconnectEvent.class).invoke(plugin,
                new DisconnectEvent(player(playerId, null), DisconnectEvent.LoginStatus.CANCELLED_BY_PROXY));
        assertFalse(Files.exists(record(playerId)));
        assertEquals(0, scheduled.get());
        Files.createDirectory(record(playerId)); // Actual readString IOException, not a synthetic result.
        assertSame(waiting, choose(playerId).getInitialServer().orElseThrow());
    }

    private PlayerChooseInitialServerEvent choose(UUID id) throws Exception {
        var event = new PlayerChooseInitialServerEvent(player(id, null), waiting);
        EventTask task = (EventTask) type.getMethod("onChooseInitialServer", PlayerChooseInitialServerEvent.class)
                .invoke(plugin, event);
        AtomicInteger resumes = new AtomicInteger();
        task.execute(new Continuation() {
            @Override public void resume() { resumes.incrementAndGet(); }
            @Override public void resumeWithException(Throwable error) { fail(error); }
        });
        assertEquals(1, resumes.get());
        return event;
    }

    private Path record(UUID id) { return directory.resolve(id + ".txt"); }

    private Player player(UUID id, RegisteredServer current) {
        ServerConnection connection = current == null ? null : fixture(ServerConnection.class,
                (method, args) -> method.equals("getServerInfo") ? current.getServerInfo() : null);
        return fixture(Player.class, (method, args) -> switch (method) {
            case "getUniqueId" -> id;
            case "getCurrentServer" -> Optional.ofNullable(connection);
            default -> throw new AssertionError(method);
        });
    }

    private RegisteredServer backend(String name) {
        var info = new ServerInfo(name, new InetSocketAddress("127.0.0.1", 1));
        return fixture(RegisteredServer.class, (method, args) -> method.equals("getServerInfo") ? info : null);
    }

    private static <T> T fixture(Class<T> type, BiFunction<String, Object[], Object> call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) ->
                switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> "W08" + type.getSimpleName();
                    default -> call.apply(method.getName(), args);
                }));
    }
}
