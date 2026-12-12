package com.LZAlien.lASVCPlugin.gateway

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Requires a real LAS LOG connection ID from registration, never a locally invented session. */
class AdmissionRequest(
    val connectionId: String,
    val transferId: String,
    val transferSequence: Long,
    val targetServerId: String,
    val targetServerName: String? = null,
    val endpointRevision: Long? = null,
    val resolvedTarget: (String) -> CompletionStage<Unit> = { CompletableFuture.completedFuture(Unit) },
) {
    init {
        require(OPAQUE_ID.matches(connectionId) && OPAQUE_ID.matches(transferId) && OPAQUE_ID.matches(targetServerId)) {
            "Gateway identifiers must be URL-safe opaque values"
        }
        require(transferSequence in 1..9_007_199_254_740_991L) {
            "Transfer sequence must be a positive exact wire integer"
        }
    }

    override fun toString(): String = "AdmissionRequest(connectionId=$connectionId, transferId=$transferId, " +
        "transferSequence=$transferSequence, targetServerId=$targetServerId)"

    companion object {
        private val OPAQUE_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
