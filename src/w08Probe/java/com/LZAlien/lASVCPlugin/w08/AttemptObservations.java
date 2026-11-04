package com.LZAlien.lASVCPlugin.w08;

import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/** THROWAWAY observation state, not authentication, retry policy or a registered connection. */
public final class AttemptObservations<C> {
    private record State(UUID id, long started, boolean profileObserved) { }
    public record End(UUID attemptId, String observation) { }
    private final IdentityHashMap<C, State> attempts = new IdentityHashMap<>();
    private final int capacity;
    private final long lifetimeNanos;

    public AttemptObservations(int capacity, Duration lifetime) {
        if (capacity < 1 || lifetime.isNegative() || lifetime.isZero()) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.lifetimeNanos = lifetime.toNanos();
    }

    public synchronized UUID begin(C connection, long now) {
        if (attempts.containsKey(connection)) throw new IllegalStateException("Already observed");
        if (attempts.size() >= capacity) return null;
        UUID id = UUID.randomUUID();
        attempts.put(connection, new State(id, now, false));
        return id;
    }

    public synchronized UUID profile(C connection) {
        State state = attempts.get(connection);
        if (state == null) return null;
        attempts.put(connection, new State(state.id(), state.started(), true));
        return state.id();
    }

    public synchronized UUID id(C connection) {
        State state = attempts.get(connection);
        return state == null ? null : state.id();
    }

    public synchronized List<End> sweep(long now, java.util.function.Predicate<C> active) {
        List<End> ended = new ArrayList<>();
        var iterator = attempts.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            State state = entry.getValue();
            String outcome = !active.test(entry.getKey())
                    ? (state.profileObserved() ? "CLOSED_AFTER_PROFILE" : "INCOMPLETE_UNKNOWN")
                    : now - state.started() >= lifetimeNanos ? "EXPIRED_STILL_ACTIVE" : null;
            if (outcome != null) {
                ended.add(new End(state.id(), outcome));
                iterator.remove();
            }
        }
        return ended;
    }

    public synchronized List<End> shutdown() {
        List<End> ended = attempts.values().stream()
                .map(state -> new End(state.id(), "PROXY_SHUTDOWN")).toList();
        attempts.clear();
        return ended;
    }
}
