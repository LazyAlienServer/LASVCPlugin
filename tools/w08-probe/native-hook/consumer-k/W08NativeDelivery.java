// THROWAWAY W08-K: one explicit required local consumer, bounded invocation/receipt/broadcast.
package com.velocitypowered.proxy.connection;

import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.proxy.W08NativeReceipt;
import com.velocitypowered.api.proxy.W08RequiredConsumer;
import com.velocitypowered.proxy.VelocityServer;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class W08NativeDelivery {
    private record Envelope(W08NativeObservationEvent event, CompletableFuture<Void> confirmation) { }
    private final VelocityServer server;
    private final int capacity = Integer.getInteger("las.w08.delivery.capacity", 64);
    private final long callbackMillis = Long.getLong("las.w08.delivery.timeoutMs", 1000L);
    private final String expectedOwner = System.getProperty("las.w08.consumer.owner", "las-w08-native-observer");
    private final ArrayBlockingQueue<Envelope> queue;
    private final IdentityHashMap<W08NativeObservation, Boolean> live = new IdentityHashMap<>();
    private final Thread worker;
    private final ThreadPoolExecutor invocation;
    private W08RequiredConsumer consumer;
    private boolean registrationFrozen;
    private boolean accepting = true;
    private boolean stopping;
    private boolean inFlight;
    private volatile boolean healthy = true;
    private long produced, delivered, dropped, failed, overflow, trackRejected;
    private long requiredAcknowledged, broadcastCompleted, invocationStarted;
    private int peakQueue, peakTracked;

    public W08NativeDelivery(VelocityServer server) {
        if (!Boolean.getBoolean("las.w08.native.lifecycle") || capacity < 1 || capacity > 256
                || callbackMillis < 100 || callbackMillis > 2000
                || !expectedOwner.matches("[a-z0-9_-]{1,64}")) throw new IllegalStateException("W08-K fixture bounds required");
        this.server = server;
        queue = new ArrayBlockingQueue<>(capacity);
        invocation = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "W08-K-required-consumer");
            thread.setDaemon(true);
            return thread;
        });
        worker = new Thread(this::consume, "W08-K-native-delivery");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void registerConsumer(String owner, W08RequiredConsumer required) {
        Objects.requireNonNull(required);
        if (!expectedOwner.equals(owner)) throw new IllegalArgumentException("W08 required consumer owner mismatch");
        if (consumer != null || registrationFrozen || !accepting || stopping || !healthy) {
            throw new IllegalStateException("W08 consumer registration sealed");
        }
        consumer = required;
    }

    public synchronized boolean track(W08NativeObservation observation) {
        registrationFrozen = true;
        if (consumer == null && healthy) {
            healthy = false;
            failure("REQUIRED_CONSUMER_MISSING");
        }
        if (!healthy || !accepting || live.size() >= 128) { trackRejected++; return false; }
        live.put(observation, true);
        peakTracked = Math.max(peakTracked, live.size());
        return true;
    }

    public synchronized void untrack(W08NativeObservation observation) { live.remove(observation); }
    public synchronized boolean healthy() { return healthy && consumer != null && accepting && !stopping; }

    public synchronized boolean offer(W08NativeObservationEvent event, CompletableFuture<Void> confirmation) {
        produced++;
        if (!healthy || consumer == null || stopping) {
            dropped++;
            confirmation.completeExceptionally(new IllegalStateException("W08 delivery unavailable"));
            return false;
        }
        if (!queue.offer(new Envelope(event, confirmation))) {
            overflow++;
            dropped++;
            healthy = false;
            confirmation.completeExceptionally(new IllegalStateException("W08 delivery overflow"));
            dropQueued();
            failure("QUEUE_OVERFLOW");
            return false;
        }
        peakQueue = Math.max(peakQueue, queue.size());
        return true;
    }

    private synchronized void dropQueued() {
        Envelope item;
        while ((item = queue.poll()) != null) {
            dropped++;
            item.confirmation().completeExceptionally(new IllegalStateException("W08 unsent event dropped"));
        }
    }

    private void failure(String reason) {
        System.out.println("W08_DELIVERY {\"kind\":\"DELIVERY_FAILURE\",\"reason\":\"" + reason + "\"}");
    }

    private long remaining(long deadline) throws java.util.concurrent.TimeoutException {
        long value = deadline - System.nanoTime();
        if (value <= 0) throw new java.util.concurrent.TimeoutException("W08 local processing deadline");
        return value;
    }

    private void consume() {
        while (true) {
            Envelope item;
            synchronized (this) {
                if (stopping && queue.isEmpty()) return;
                item = queue.poll();
                if (item != null) inFlight = true;
            }
            if (item == null) {
                try { Thread.sleep(5); } catch (InterruptedException ignored) { return; }
                continue;
            }
            String reason = "REQUIRED_CONSUMER_FAILED";
            try {
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(callbackMillis);
                W08RequiredConsumer selected;
                synchronized (this) { selected = consumer; invocationStarted++; }
                // Invocation itself may block or throw. Neither runs on the delivery/native I/O thread.
                CompletionStage<W08NativeReceipt> stage = invocation.submit(() -> selected.accept(item.event()))
                        .get(remaining(deadline), TimeUnit.NANOSECONDS);
                if (stage == null) throw new IllegalStateException("W08 null consumer stage");
                W08NativeReceipt receipt = stage.toCompletableFuture().get(remaining(deadline), TimeUnit.NANOSECONDS);
                var event = item.event();
                if (receipt == null || !receipt.handle().equals(event.snapshot().handle())
                        || receipt.sequence() != event.snapshot().sequence() || !receipt.kind().equals(event.kind())) {
                    reason = "RECEIPT_MISMATCH";
                    throw new IllegalStateException("W08 receipt key differs");
                }
                synchronized (this) { requiredAcknowledged++; }
                // Broadcast is separately bounded. Its normal future can follow swallowed listener errors.
                reason = "BROADCAST_COMPLETION_FAILED";
                server.getEventManager().fire(event).get(remaining(deadline), TimeUnit.NANOSECONDS);
                synchronized (this) {
                    broadcastCompleted++;
                    delivered++;
                    item.confirmation().complete(null);
                }
            } catch (Exception exception) {
                synchronized (this) {
                    failed++;
                    healthy = false;
                    item.confirmation().completeExceptionally(new IllegalStateException(reason));
                    dropQueued();
                }
                failure(reason);
            } finally {
                synchronized (this) { inFlight = false; }
            }
        }
    }

    public Map<String, Object> shutdown() {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        List<W08NativeObservation> closing;
        synchronized (this) { accepting = false; registrationFrozen = true; closing = List.copyOf(live.keySet()); }
        var closes = closing.stream().map(W08NativeObservation::shutdownClose).toList();
        long closeFailures = 0;
        for (var close : closes) {
            try { close.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (Exception exception) { closeFailures++; healthy = false; }
        }
        synchronized (this) { stopping = true; }
        try { worker.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); healthy = false; }
        invocation.shutdownNow();
        try { invocation.awaitTermination(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); healthy = false; }
        synchronized (this) {
            boolean drained = !worker.isAlive() && queue.isEmpty() && !inFlight && invocation.isTerminated();
            if (!drained) { healthy = false; dropQueued(); }
            var result = new LinkedHashMap<String, Object>();
            result.put("kind", "SHUTDOWN_DELIVERY");
            result.put("healthy", healthy);
            result.put("drained", drained);
            result.put("capacity", capacity);
            result.put("callbackTimeoutMs", callbackMillis);
            result.put("peakQueue", peakQueue);
            result.put("peakTracked", peakTracked);
            result.put("remainingTracked", live.size());
            result.put("produced", produced);
            result.put("delivered", delivered);
            result.put("dropped", dropped);
            result.put("failed", failed);
            result.put("overflow", overflow);
            result.put("trackRejected", trackRejected);
            result.put("pending", queue.size() + (inFlight ? 1 : 0));
            result.put("closeFailures", closeFailures);
            result.put("requiredAcknowledged", requiredAcknowledged);
            result.put("broadcastCompleted", broadcastCompleted);
            result.put("invocationStarted", invocationStarted);
            result.put("consumerInvocationActive", invocation.getActiveCount());
            result.put("consumerExecutorTerminated", invocation.isTerminated());
            result.put("consumerRegistered", consumer != null);
            result.put("registrationFrozen", registrationFrozen);
            return result;
        }
    }
}
