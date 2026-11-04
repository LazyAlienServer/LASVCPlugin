package com.LZAlien.lASVCPlugin.gateway.login

import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Accepted selection rules only. This function does not query services, create routes/windows or grant access. */
object RoutingRules {
    sealed interface Profile {
        data class Found(val uuid: UUID) : Profile
        data object Absent : Profile
        data object Unavailable : Profile
    }
    data class NameRoute(val nameKey: String, val mode: AuthenticationMode)
    data class RetryWindow(val nameKey: String, val expiresAt: Instant)
    data class Selection(val method: RoutingMethod, val mode: AuthenticationMode, val expectedPremiumUuid: UUID?, val reason: String)

    fun select(hello: LoginHello, profile: Profile, route: NameRoute?, window: RetryWindow?, now: Instant): Selection {
        validateHello(hello)
        if (hello.uuidSource == UuidSource.CLIENT) {
            return when (profile) {
                is Profile.Found -> if (hello.declaredUuid == profile.uuid) {
                    Selection(RoutingMethod.UUID_HINT, AuthenticationMode.PREMIUM, profile.uuid, "UUID_PROFILE_MATCH")
                } else Selection(RoutingMethod.UUID_HINT, AuthenticationMode.OFFLINE, null, "UUID_PROFILE_MISMATCH")
                Profile.Absent -> Selection(RoutingMethod.UUID_HINT, AuthenticationMode.OFFLINE, null, "PROFILE_ABSENT")
                Profile.Unavailable -> throw LoginFailure("PROFILE_LOOKUP_UNAVAILABLE")
            }
        }
        val key = hello.exactName.lowercase(Locale.ROOT)
        if (route != null) {
            if (route.nameKey != key) throw LoginFailure("ROUTING_REFERENCE_MISMATCH")
            return Selection(RoutingMethod.LEGACY_NAME, route.mode, null, "LEGACY_ROUTE")
        }
        if (window != null) {
            if (window.nameKey != key) throw LoginFailure("ROUTING_REFERENCE_MISMATCH")
            if (now.isBefore(window.expiresAt)) {
                return Selection(RoutingMethod.LEGACY_NAME, AuthenticationMode.OFFLINE, null, "LEGACY_RETRY_WINDOW")
            }
        }
        return when (profile) {
            is Profile.Found -> Selection(RoutingMethod.LEGACY_NAME, AuthenticationMode.PREMIUM, null, "LEGACY_PROFILE_PRESENT")
            Profile.Absent -> Selection(RoutingMethod.LEGACY_NAME, AuthenticationMode.OFFLINE, null, "PROFILE_ABSENT")
            Profile.Unavailable -> throw LoginFailure("PROFILE_LOOKUP_UNAVAILABLE")
        }
    }

    fun validateHello(hello: LoginHello) {
        if (!Regex("[A-Za-z0-9_]{1,16}").matches(hello.exactName) || hello.clientProtocol <= 0 || hello.effectiveProtocol <= 0) {
            throw LoginFailure("INVALID_LOGIN_INPUT")
        }
        if (hello.uuidSource !in setOf(UuidSource.CLIENT, UuidSource.ABSENT)) throw LoginFailure("UUID_SOURCE_UNSUPPORTED")
        if ((hello.uuidSource == UuidSource.CLIENT) != (hello.declaredUuid != null)) throw LoginFailure("UUID_SOURCE_MISMATCH")
    }

    fun offlineUuid(exactName: String): UUID = UUID.nameUUIDFromBytes("OfflinePlayer:$exactName".toByteArray(Charsets.UTF_8))
}
