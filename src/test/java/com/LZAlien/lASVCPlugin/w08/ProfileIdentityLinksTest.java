package com.LZAlien.lASVCPlugin.w08;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProfileIdentityLinksTest {
    @Test void equalProfileValuesAndUnknownPlayersNeverGuessAnAttempt() {
        var links = new ProfileIdentityLinks(2, Duration.ofSeconds(1));
        var id = UUID.randomUUID();
        var original = new String("same UUID/name");
        links.begin(id, 0);
        links.profile(id, original, original, 1);
        assertNull(links.player(new Object(), new String(original), 2).attemptId());
        var player = new Object();
        assertEquals(id, links.player(player, original, 2).attemptId());
        assertEquals("SECOND_PLAYER", links.player(new Object(), original, 2).source());
        var replaced = links.player(player, new String(original), 3);
        assertEquals(id, replaced.attemptId());
        assertEquals("PLAYER_IDENTITY", replaced.source());
        assertFalse(replaced.sameProfileObject());
    }

    @Test void onlyExplicitSameEventRewriteConnectsDistinctProfileObjects() {
        var links = new ProfileIdentityLinks(2, Duration.ofSeconds(1));
        var id = UUID.randomUUID();
        var original = new Object();
        var result = new Object();
        links.begin(id, 0);
        links.profile(id, original, original, 1);
        assertEquals(id, links.profile(null, original, result, 2).attemptId());
        assertEquals(id, links.player(new Object(), result, 3).attemptId());
        assertNull(links.profile(null, new Object(), result, 3).attemptId());
    }

    @Test void expiryRemovesEveryAliasAndPlayerWithoutRevivalOrDeadlineExtension() {
        var links = new ProfileIdentityLinks(1, Duration.ofNanos(10));
        var id = UUID.randomUUID();
        var a = new Object();
        var b = new Object();
        var player = new Object();
        links.begin(id, 0);
        links.profile(id, a, b, 1);
        links.player(player, b, 2);
        links.profile(null, b, a, 9);
        assertNull(links.player(player, a, 10).attemptId());
        assertNull(links.profile(id, a, b, 11).attemptId());
        links.begin(UUID.randomUUID(), 11); // Capacity is released, not an old-attempt revival.
    }

    @Test void conflictingSharedProfileInvalidatesBothAttempts() {
        var links = new ProfileIdentityLinks(2, Duration.ofSeconds(1));
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var shared = new Object();
        links.begin(a, 0);
        links.begin(b, 0);
        links.profile(a, shared, shared, 1);
        assertEquals("CONFLICT", links.profile(b, shared, shared, 2).source());
        assertNull(links.player(new Object(), shared, 3).attemptId());
        assertNull(links.profile(a, shared, shared, 3).attemptId());
    }

    @Test void profileAliasOverflowInvalidatesTheWholeObservation() {
        var links = new ProfileIdentityLinks(1, Duration.ofSeconds(1));
        var id = UUID.randomUUID();
        Object first = new Object();
        Object previous = first;
        links.begin(id, 0);
        links.profile(id, first, first, 1);
        for (int i = 0; i < 7; i++) {
            Object next = new Object();
            assertEquals(id, links.profile(null, previous, next, 2).attemptId());
            previous = next;
        }
        assertEquals("ALIAS_LIMIT", links.profile(null, previous, new Object(), 3).source());
        assertNull(links.player(new Object(), first, 4).attemptId());
    }
}
