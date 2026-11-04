package com.LZAlien.lASVCPlugin.w08;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AttemptObservationsTest {
    @Test void equalNamesDoNotCorrelateDistinctConnections() {
        var observations = new AttemptObservations<String>(2, Duration.ofSeconds(1));
        var a = new String("same");
        var b = new String("same");
        assertNotEquals(observations.begin(a, 0), observations.begin(b, 0));
        assertNull(observations.id(new String("same")));
        assertEquals(2, observations.sweep(0, ignored -> false).size());
        assertNull(observations.profile(a));
    }

    @Test void closureIsUnknownAndProfileProgressIsNotInvalidCredentials() {
        var observations = new AttemptObservations<Object>(2, Duration.ofSeconds(1));
        var a = new Object();
        var b = new Object();
        var aId = observations.begin(a, 0);
        var bId = observations.begin(b, 0);
        assertEquals(bId, observations.profile(b));
        var ended = observations.sweep(1, ignored -> false);
        assertTrue(ended.contains(new AttemptObservations.End(aId, "INCOMPLETE_UNKNOWN")));
        assertTrue(ended.contains(new AttemptObservations.End(bId, "CLOSED_AFTER_PROFILE")));
        assertTrue(observations.sweep(2, ignored -> false).isEmpty());
    }

    @Test void activeExpiryDoesNotInventFailureAndLateProfileCannotReviveTracking() {
        var observations = new AttemptObservations<Object>(1, Duration.ofSeconds(1));
        var connection = new Object();
        var id = observations.begin(connection, 0);
        assertTrue(observations.sweep(999_999_999, ignored -> true).isEmpty());
        assertEquals(java.util.List.of(new AttemptObservations.End(id, "EXPIRED_STILL_ACTIVE")),
                observations.sweep(1_000_000_000, ignored -> true));
        assertNull(observations.profile(connection));
        assertTrue(observations.shutdown().isEmpty());
    }

    @Test void capacityAndShutdownAreBoundedAndDoNotResetAnAttemptDeadline() {
        var observations = new AttemptObservations<Object>(1, Duration.ofSeconds(1));
        var connection = new Object();
        var id = observations.begin(connection, 0);
        assertThrows(IllegalStateException.class, () -> observations.begin(connection, 10));
        assertNull(observations.begin(new Object(), 10));
        assertEquals(java.util.List.of(new AttemptObservations.End(id, "PROXY_SHUTDOWN")), observations.shutdown());
        assertNotNull(observations.begin(new Object(), 11));
    }
}
