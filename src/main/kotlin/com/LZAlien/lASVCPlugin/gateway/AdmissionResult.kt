package com.LZAlien.lASVCPlugin.gateway

import java.time.Instant

sealed interface AdmissionResult {
    data class Allowed(val decisionId: String? = null, val expiresAt: Instant? = null, val executionVersion: Long? = null,
                       val resolvedServerId: String? = null, val stillCurrent: () -> Boolean = { true }) : AdmissionResult
    data class Denied(val reasonCode: String) : AdmissionResult
    data class Unavailable(val reasonCode: String) : AdmissionResult
}
