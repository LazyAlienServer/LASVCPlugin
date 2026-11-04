// THROWAWAY W08-I: actual EventManager failure/late-effect and native registry probes.
// No credentials, business acknowledgement, route/window or gameplay authority.
package com.las.w08lifecycle;

import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

public final class W08LifecycleFixture {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Gson gson = new Gson();
    private final AtomicBoolean firstResult = new AtomicBoolean();
    private final String mode = System.getProperty("las.w08.lifecycle.mode", "");
    private final Path control = Path.of(System.getProperty("las.w08.lifecycle.control", ""));
    private long sequence;

    @Inject public W08LifecycleFixture(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.lifecycle.fixture") || !Boolean.getBoolean("las.w08.native.lifecycle")
                || !java.util.Set.of("throw-sync", "throw-async", "late", "registry").contains(mode)
                || !control.isAbsolute() || !Files.isDirectory(control)) {
            throw new IllegalStateException("W08-I isolated fixture inputs required");
        }
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        emit("INVENTORY", "plugins", proxy.getPluginManager().getPlugins().stream()
                .map(plugin -> plugin.getDescription().getId()).sorted().toList());
    }

    @Subscribe public void pre(PreLoginEvent event) {
        if (!event.getUsername().matches("W08I[A-Za-z0-9]{1,12}")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W08-I only")));
            return;
        }
        event.setResult(event.getUsername().startsWith("W08IOff")
                ? PreLoginEvent.PreLoginComponentResult.forceOfflineMode()
                : PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
        emit("PRE", "name", event.getUsername(), "snapshot", event.getConnection().w08NativeSnapshot());
    }

    @Subscribe public EventTask login(LoginEvent event) {
        emit("LOGIN_ENTER", "name", event.getPlayer().getUsername(), "snapshot", event.getPlayer().w08NativeSnapshot());
        Runnable allow = () -> {
            event.setResult(ResultedEvent.ComponentResult.allowed());
            emit("LOGIN_RELEASE", "name", event.getPlayer().getUsername());
        };
        if (mode.equals("registry")) { allow.run(); return null; }
        return EventTask.resumeWhenComplete(awaitFile("release-login", allow));
    }

    @Subscribe(priority = Short.MAX_VALUE) public EventTask nativeEvent(W08NativeObservationEvent event) {
        emit("CALLBACK_ENTER", "eventKind", event.kind(), "snapshot", event.snapshot());
        if (!event.kind().equals("RESULT") || !firstResult.compareAndSet(false, true)) return null;
        if (mode.equals("throw-sync")) {
            emit("CALLBACK_THROW", "failureKind", "SYNCHRONOUS", "handle", event.snapshot().handle());
            throw new IllegalStateException("W08-I EXPECTED synchronous observer failure");
        }
        if (mode.equals("throw-async")) {
            emit("CALLBACK_THROW", "failureKind", "ASYNC_CONTINUATION", "handle", event.snapshot().handle());
            return EventTask.resumeWhenComplete(CompletableFuture.failedFuture(
                    new IllegalStateException("W08-I EXPECTED asynchronous observer failure")));
        }
        if (mode.equals("late")) {
            return EventTask.resumeWhenComplete(awaitFile("release-callback", () ->
                    emit("CALLBACK_LATE_EFFECT", "handle", event.snapshot().handle(),
                            "capturedSnapshot", event.snapshot(), "releaseFileObserved", true)));
        }
        return null;
    }

    @Subscribe(priority = Short.MIN_VALUE) public void tail(W08NativeObservationEvent event) {
        emit("CALLBACK_TAIL", "eventKind", event.kind(), "snapshot", event.snapshot(), "closeCause", event.closeCause());
    }

    @Subscribe public void noBackend(ServerPreConnectEvent event) {
        emit("TARGET_REFUSED", "name", event.getPlayer().getUsername(), "snapshot", event.getPlayer().w08NativeSnapshot());
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        event.getPlayer().disconnect(Component.text("W08-I fixture target refused"));
    }

    private CompletableFuture<Void> awaitFile(String filename, Runnable effect) {
        var done = new CompletableFuture<Void>();
        var finished = new AtomicBoolean();
        var task = new AtomicReference<ScheduledTask>();
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        task.set(proxy.getScheduler().buildTask(this, () -> {
            boolean released = Files.isRegularFile(control.resolve(filename));
            if (!released && System.nanoTime() < deadline) return;
            if (!finished.compareAndSet(false, true)) return;
            try {
                if (!released) {
                    emit("GATE_DEADLINE", "file", filename);
                    done.completeExceptionally(new IllegalStateException("W08-I fixture gate not released"));
                } else {
                    effect.run();
                    done.complete(null);
                }
            } finally {
                ScheduledTask scheduled = task.get();
                if (scheduled != null) scheduled.cancel();
            }
        }).delay(Duration.ofMillis(10)).repeat(Duration.ofMillis(20)).schedule());
        return done;
    }

    private synchronized void emit(String kind, Object... pairs) {
        var record = new LinkedHashMap<String, Object>();
        record.put("kind", kind);
        record.put("fixtureSequence", ++sequence);
        for (int index = 0; index < pairs.length; index += 2) record.put((String) pairs[index], pairs[index + 1]);
        logger.info("W08_I {}", gson.toJson(record));
    }
}
