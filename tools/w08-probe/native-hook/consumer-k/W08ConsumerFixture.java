// THROWAWAY W08-K required-consumer fault fixture. Never a remote/business acceptance provider.
package com.las.w08consumer;

import com.google.gson.Gson;
import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.W08NativeReceipt;
import com.velocitypowered.api.proxy.W08RequiredConsumer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

public final class W08ConsumerFixture {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Gson gson = new Gson();
    private final String mode = System.getProperty("las.w08.consumer.fixture.mode");
    private final Path control = Path.of(System.getProperty("las.w08.consumer.fixture.control"));
    private final AtomicInteger results = new AtomicInteger();
    private final AtomicReference<W08NativeReceipt> firstReceipt = new AtomicReference<>();
    private final AtomicBoolean broadcastFault = new AtomicBoolean();
    private final AtomicBoolean lateRegistration = new AtomicBoolean();
    private final W08RequiredConsumer consumer = this::accept;

    @Inject public W08ConsumerFixture(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.consumer.fixture") || !control.isAbsolute() || !Files.isDirectory(control)) {
            throw new IllegalStateException("W08-K fixture only");
        }
        this.proxy = proxy;
        this.logger = logger;
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        if (mode.equals("ownership")) rejectRegistration("UNKNOWN_OWNER", new Object());
        if (!mode.equals("missing")) {
            try {
                proxy.registerW08RequiredConsumer(this, consumer);
                emit("CONSUMER_REGISTERED", "mode", mode);
            } catch (RuntimeException failure) {
                if (!mode.equals("owner-mismatch")) throw failure;
                emit("REGISTRATION_REJECTED", "case", "OWNER_ID");
            }
        }
        if (mode.equals("ownership")) rejectRegistration("DUPLICATE", this);
        emit("INVENTORY", "plugins", proxy.getPluginManager().getPlugins().stream()
                .map(plugin -> plugin.getDescription().getId()).sorted().toList());
    }

    private void rejectRegistration(String label, Object owner) {
        try { proxy.registerW08RequiredConsumer(owner, consumer); emit("REGISTRATION_UNEXPECTED", "case", label); }
        catch (RuntimeException expected) { emit("REGISTRATION_REJECTED", "case", label); }
    }

    @Subscribe public void pre(PreLoginEvent event) {
        if (!event.getUsername().matches("W08K[A-Za-z0-9]{1,12}")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W08-K only")));
            return;
        }
        if (mode.equals("ownership") && lateRegistration.compareAndSet(false, true)) rejectRegistration("AFTER_TRACK", this);
        event.setResult(event.getUsername().startsWith("W08KOff")
                ? PreLoginEvent.PreLoginComponentResult.forceOfflineMode()
                : PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
        emit("PRE", "name", event.getUsername(), "snapshot", event.getConnection().w08NativeSnapshot());
    }

    @Subscribe public void login(LoginEvent event) {
        emit("LOGIN", "name", event.getPlayer().getUsername(), "snapshot", event.getPlayer().w08NativeSnapshot());
        // Default Login result stays allowed; the native receipt/identity guard must now do the work.
    }

    @Subscribe public void disconnected(DisconnectEvent event) {
        emit("DISCONNECTED", "name", event.getPlayer().getUsername());
    }

    @Subscribe public void target(ServerPreConnectEvent event) {
        emit("TARGET_REFUSED", "name", event.getPlayer().getUsername(), "snapshot", event.getPlayer().w08NativeSnapshot());
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        event.getPlayer().disconnect(Component.text("W08-K independent target refusal"));
    }

    private CompletionStage<W08NativeReceipt> accept(W08NativeObservationEvent event) {
        emit("CONSUMER_ENTER", "eventKind", event.kind(), "snapshot", event.snapshot(), "closeCause", event.closeCause());
        W08NativeReceipt receipt = new W08NativeReceipt(event.snapshot().handle(), event.snapshot().sequence(), event.kind());
        if (!event.kind().equals("RESULT")) return CompletableFuture.completedFuture(receipt);
        int count = results.incrementAndGet();
        if (mode.equals("replay")) {
            if (count == 1) firstReceipt.set(receipt);
            else return CompletableFuture.completedFuture(firstReceipt.get());
        }
        if (count != 1) return CompletableFuture.completedFuture(receipt);
        return switch (mode) {
            case "throw" -> throw new IllegalStateException("W08-K expected required-consumer throw");
            case "failed" -> CompletableFuture.failedFuture(new IllegalStateException("W08-K expected failed receipt"));
            case "null" -> null;
            case "wrong" -> CompletableFuture.completedFuture(new W08NativeReceipt(receipt.handle(), receipt.sequence() + 1, receipt.kind()));
            case "ack-gate", "late", "close" -> awaitFile(receipt);
            case "blocking", "hung" -> {
                while (!Files.isRegularFile(control.resolve("release"))) {
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { /* Deliberately not preemptible. */ }
                }
                emit("BLOCKING_RETURN", "receipt", receipt);
                yield CompletableFuture.completedFuture(receipt);
            }
            default -> CompletableFuture.completedFuture(receipt);
        };
    }

    private CompletableFuture<W08NativeReceipt> awaitFile(W08NativeReceipt receipt) {
        var done = new CompletableFuture<W08NativeReceipt>();
        var finished = new AtomicBoolean();
        var task = new AtomicReference<ScheduledTask>();
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        task.set(proxy.getScheduler().buildTask(this, () -> {
            boolean released = Files.isRegularFile(control.resolve("release"));
            if (!released && System.nanoTime() < deadline) return;
            if (!finished.compareAndSet(false, true)) return;
            if (released) { emit("RECEIPT_RETURN", "receipt", receipt); done.complete(receipt); }
            else { emit("GATE_DEADLINE", "mode", mode); done.completeExceptionally(new IllegalStateException("Fixture gate deadline")); }
            ScheduledTask scheduled = task.get();
            if (scheduled != null) scheduled.cancel();
        }).delay(Duration.ofMillis(10)).repeat(Duration.ofMillis(20)).schedule());
        return done;
    }

    @Subscribe public EventTask broadcast(W08NativeObservationEvent event) {
        emit("BROADCAST", "eventKind", event.kind(), "snapshot", event.snapshot());
        if (event.kind().equals("RESULT") && broadcastFault.compareAndSet(false, true)) {
            if (mode.equals("optional-throw")) throw new IllegalStateException("W08-K expected optional listener failure");
            if (mode.equals("optional-stall")) return EventTask.resumeWhenComplete(new CompletableFuture<Void>());
        }
        return null;
    }

    private synchronized void emit(String kind, Object... pairs) {
        var value = new java.util.LinkedHashMap<String, Object>();
        value.put("kind", kind);
        for (int index = 0; index < pairs.length; index += 2) value.put((String) pairs[index], pairs[index + 1]);
        logger.info("W08_K {}", gson.toJson(value));
    }
}
