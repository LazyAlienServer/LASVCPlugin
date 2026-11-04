package com.LZAlien.lASVCPlugin.gateway.login

import java.util.UUID
import java.util.concurrent.CompletionStage

/** Independent physical-close port: usable before an attempt/Player/connection reply exists. */
data class NativeConnectionEnd(
    val operationId: UUID,
    val nativeHandle: UUID,
    val reason: String,
    val sequence: Long? = null,
    val kind: String? = null,
    val outcome: String? = null,
    val closeCause: String? = null,
)

fun interface NativeConnectionLifecycle {
    /** A failed/unknown transport must not be reported as a durable native-close acknowledgement. */
    fun endNativeConnection(request: NativeConnectionEnd): CompletionStage<Unit>
}

/** Exact accepted closure evidence,never inferred from a database END or an absent local owner. */
fun interface NativeClosureLookup {
    fun physicalClosure(nativeHandle: UUID): CompletionStage<Boolean>
}

/** Optional durable adapter health;native registration must refuse new work after a local store fault. */
interface NativeClosureHealth { fun acceptingNativeWork(): Boolean }
