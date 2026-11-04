package com.LZAlien.lASVCPlugin.gateway.login

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class RoutingRulesTest {
    private val now = Instant.parse("2026-10-26T00:00:00Z")
    private val official = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val hint = LoginHello("Steve", 764, 764, UuidSource.CLIENT, official)
    private val absent = LoginHello("Steve", 758, 758, UuidSource.ABSENT, null)

    @Test fun `matching client UUID ignores opposite route and retry window but still selects premium authentication`() {
        val selected = RoutingRules.select(hint, RoutingRules.Profile.Found(official),
            RoutingRules.NameRoute("steve", AuthenticationMode.OFFLINE), RoutingRules.RetryWindow("steve", now.plusSeconds(20)), now)
        assertEquals(RoutingMethod.UUID_HINT, selected.method)
        assertEquals(AuthenticationMode.PREMIUM, selected.mode)
        assertEquals(official, selected.expectedPremiumUuid)
    }
    @Test fun `unequal or absent official profile selects exact-name offline identity despite premium route`() {
        val route = RoutingRules.NameRoute("steve", AuthenticationMode.PREMIUM)
        assertEquals(AuthenticationMode.OFFLINE, RoutingRules.select(hint.copy(declaredUuid = UUID.randomUUID()), RoutingRules.Profile.Found(official), route, null, now).mode)
        assertEquals(AuthenticationMode.OFFLINE, RoutingRules.select(hint, RoutingRules.Profile.Absent, route, null, now).mode)
        assertNotEquals(RoutingRules.offlineUuid("Steve"), RoutingRules.offlineUuid("steve"))
    }
    @Test fun `lookup outage on UUID branch cannot use a name route or window`() {
        val failure = assertThrows(LoginFailure::class.java) {
            RoutingRules.select(hint, RoutingRules.Profile.Unavailable, RoutingRules.NameRoute("steve", AuthenticationMode.OFFLINE),
                RoutingRules.RetryWindow("steve", now.plusSeconds(10)), now)
        }
        assertEquals("PROFILE_LOOKUP_UNAVAILABLE", failure.reasonCode)
    }
    @Test fun `no UUID route dominates window and profile without downgrade`() {
        val selected = RoutingRules.select(absent, RoutingRules.Profile.Absent, RoutingRules.NameRoute("steve", AuthenticationMode.PREMIUM),
            RoutingRules.RetryWindow("steve", now.plusSeconds(20)), now)
        assertEquals(RoutingMethod.LEGACY_NAME, selected.method)
        assertEquals(AuthenticationMode.PREMIUM, selected.mode)
    }
    @Test fun `only an effective compatibility window changes unknown-route selection`() {
        assertEquals(AuthenticationMode.OFFLINE, RoutingRules.select(absent, RoutingRules.Profile.Found(official), null,
            RoutingRules.RetryWindow("steve", now.plusSeconds(1)), now).mode)
        assertEquals(AuthenticationMode.PREMIUM, RoutingRules.select(absent, RoutingRules.Profile.Found(official), null,
            RoutingRules.RetryWindow("steve", now), now).mode)
        assertEquals(AuthenticationMode.OFFLINE, RoutingRules.select(absent, RoutingRules.Profile.Absent, null, null, now).mode)
    }
    @Test fun `malformed translated and unknown UUID provenance never become absent`() {
        for (source in listOf(UuidSource.MALFORMED, UuidSource.SYNTHESIZED, UuidSource.UNKNOWN)) {
            assertEquals("UUID_SOURCE_UNSUPPORTED", assertThrows(LoginFailure::class.java) {
                RoutingRules.select(absent.copy(uuidSource = source), RoutingRules.Profile.Absent, null, null, now)
            }.reasonCode)
        }
        assertThrows(LoginFailure::class.java) { RoutingRules.validateHello(hint.copy(declaredUuid = null)) }
        assertThrows(LoginFailure::class.java) { RoutingRules.validateHello(absent.copy(declaredUuid = official)) }
    }
    @Test fun `compatibility state references must match lowercased route name`() {
        assertThrows(LoginFailure::class.java) {
            RoutingRules.select(absent, RoutingRules.Profile.Absent, RoutingRules.NameRoute("other", AuthenticationMode.OFFLINE), null, now)
        }
        assertThrows(LoginFailure::class.java) {
            RoutingRules.select(absent, RoutingRules.Profile.Absent, null, RoutingRules.RetryWindow("other", now.plusSeconds(10)), now)
        }
    }
}
