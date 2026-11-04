package com.LZAlien.lASVCPlugin.w08;

import java.time.Duration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/** THROWAWAY bounded object-identity experiment, never an authentication or service connection ID. */
public final class ProfileIdentityLinks {
    public record Link(UUID attemptId, String source, boolean sameProfileObject) { }
    private record State(UUID id, long started) { }
    private final Map<UUID, State> live = new HashMap<>();
    private final IdentityHashMap<Object, State> profiles = new IdentityHashMap<>();
    private final IdentityHashMap<Object, State> players = new IdentityHashMap<>();
    private final int capacity;
    private final long lifetime;

    public ProfileIdentityLinks(int capacity, Duration lifetime) {
        if (capacity < 1 || lifetime.isNegative() || lifetime.isZero()) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.lifetime = lifetime.toNanos();
    }

    public synchronized void begin(UUID id, long now) {
        if (live.size() >= capacity || live.putIfAbsent(id, new State(id, now)) != null) {
            throw new IllegalStateException("Duplicate/capacity");
        }
    }

    public synchronized Link profile(UUID inboundId, Object original, Object resulting, long now) {
        expire(now);
        State state = inboundId == null ? profiles.get(original) : live.get(inboundId);
        if (state == null) return new Link(null, "UNLINKED", false);
        State previous = profiles.get(original);
        State finalPrevious = profiles.get(resulting);
        if ((previous != null && previous != state) || (finalPrevious != null && finalPrevious != state)) {
            end(state.id());
            if (previous != null) end(previous.id());
            if (finalPrevious != null) end(finalPrevious.id());
            return new Link(null, "CONFLICT", false);
        }
        // Bound aliases per attempt as well as the number of live attempts.
        long aliases = profiles.values().stream().filter(value -> value == state).count();
        int additions = (profiles.containsKey(original) ? 0 : 1)
                + (original == resulting || profiles.containsKey(resulting) ? 0 : 1);
        if (aliases + additions > 8) {
            end(state.id());
            return new Link(null, "ALIAS_LIMIT", false);
        }
        profiles.put(original, state);
        profiles.put(resulting, state);
        return new Link(state.id(), inboundId == null ? "PROFILE_IDENTITY" : "INBOUND_IDENTITY", true);
    }

    public synchronized Link player(Object player, Object profile, long now) {
        expire(now);
        State known = players.get(player);
        State matched = profiles.get(profile);
        if (known != null) return new Link(known.id(), "PLAYER_IDENTITY", matched == known);
        if (matched == null) return new Link(null, "UNLINKED", false);
        // A single exact Player is enough for this experiment; never replace it by UUID/name.
        if (players.containsValue(matched)) return new Link(null, "SECOND_PLAYER", false);
        players.put(player, matched);
        return new Link(matched.id(), "PROFILE_IDENTITY", true);
    }

    public synchronized void end(UUID id) {
        State state = live.remove(id);
        if (state == null) return;
        profiles.values().removeIf(value -> value == state);
        players.values().removeIf(value -> value == state);
    }

    private void expire(long now) {
        live.values().stream().filter(state -> now - state.started() >= lifetime)
                .map(State::id).toList().forEach(this::end);
    }
}
