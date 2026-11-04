// THROWAWAY W08-F: bounded local event completion, not durable or remote delivery.
package com.velocitypowered.proxy.connection;

import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.proxy.VelocityServer;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class W08NativeDelivery {
    private final VelocityServer server;
    private final int capacity = Integer.getInteger("las.w08.delivery.capacity", 64);
    private final long callbackMillis = Long.getLong("las.w08.delivery.timeoutMs", 1000L);
    private final ArrayBlockingQueue<W08NativeObservationEvent> queue;
    private final IdentityHashMap<W08NativeObservation, Boolean> live = new IdentityHashMap<>();
    private final Thread worker;
    private boolean accepting = true;
    private boolean stopping;
    private boolean inFlight;
    private volatile boolean healthy = true;
    private long produced, delivered, dropped, failed, overflow, trackRejected;
    private int peakQueue, peakTracked;

    public W08NativeDelivery(VelocityServer server) {
        if (!Boolean.getBoolean("las.w08.native.lifecycle") || capacity < 1 || capacity > 256
                || callbackMillis < 100 || callbackMillis > 2000) throw new IllegalStateException("W08-F fixture bounds required");
        this.server = server;
        queue = new ArrayBlockingQueue<>(capacity);
        worker = new Thread(this::consume, "W08-F-native-delivery");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized boolean track(W08NativeObservation observation) {
        if (!healthy || !accepting || live.size() >= 128) {
            trackRejected++;
            return false;
        }
        live.put(observation, true);
        peakTracked = Math.max(peakTracked, live.size());
        return true;
    }

    public synchronized void untrack(W08NativeObservation observation) { live.remove(observation); }
    public synchronized boolean healthy() { return healthy && accepting && !stopping; }

    public synchronized boolean offer(W08NativeObservationEvent event) {
        produced++;
        if (!healthy || stopping) { dropped++; return false; }
        if (!queue.offer(event)) {
            overflow++;
            dropped++;
            healthy = false;
            dropQueued();
            System.out.println("W08_DELIVERY {\"kind\":\"DELIVERY_FAILURE\",\"reason\":\"QUEUE_OVERFLOW\"}");
            return false;
        }
        peakQueue = Math.max(peakQueue, queue.size());
        return true;
    }

    private synchronized void dropQueued() {
        while (queue.poll() != null) dropped++;
    }

    private void consume() {
        while (true) {
            W08NativeObservationEvent event;
            synchronized (this) {
                if (stopping && queue.isEmpty()) return;
                event = queue.poll();
                if (event != null) inFlight = true;
            }
            if (event == null) {
                try { Thread.sleep(5); } catch (InterruptedException ignored) { return; }
                continue;
            }
            try {
                // Wait on this one dedicated thread, never on a connection event loop.
                server.getEventManager().fire(event).get(callbackMillis, TimeUnit.MILLISECONDS);
                synchronized (this) { delivered++; }
            } catch (Exception failure) {
                synchronized (this) { failed++; healthy = false; dropQueued(); }
                System.out.println("W08_DELIVERY {\"kind\":\"DELIVERY_FAILURE\",\"reason\":\"OBSERVER_COMPLETION_FAILED\"}");
            } finally {
                synchronized (this) { inFlight = false; }
            }
        }
    }

    public Map<String, Object> shutdown() {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        List<W08NativeObservation> closing;
        synchronized (this) { accepting = false; closing = List.copyOf(live.keySet()); }
        var closes = closing.stream().map(W08NativeObservation::shutdownClose).toList();
        long closeFailures = 0;
        for (var close : closes) {
            try { close.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (Exception failure) { closeFailures++; healthy = false; }
        }
        synchronized (this) { stopping = true; }
        try { worker.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); healthy = false; }
        synchronized (this) {
            boolean drained = !worker.isAlive() && queue.isEmpty() && !inFlight;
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
            return result;
        }
    }
}
