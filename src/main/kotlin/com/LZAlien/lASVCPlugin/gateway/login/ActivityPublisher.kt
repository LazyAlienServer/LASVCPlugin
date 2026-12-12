package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class ActivityArrival(val connectionId: UUID, val serverId: UUID, val transferId: UUID, val sequence: Long)
internal data class ActivitySnapshot(val revision: Long, val arrivals: List<ActivityArrival>)
internal class ActivitySession(val generation: UUID, val heartbeatSeconds: Int, val freshnessToken: UUID)
internal class ActivityHttpStatus(val status: Int) : RuntimeException()

/** Independent statistics lane. Neither a failed observation nor a failed report affects admission. */
internal class ActivityPublisher(
    private val coordinator: LoginCoordinator,
    private val backend: HttpLoginBackend,
    private val transport: GatewayHttpTransport,
    private val lane: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "laslog-gateway-activity").apply { isDaemon = true }
    },
) : AutoCloseable {
    private class Heartbeat(val snapshot: ActivitySnapshot, val body: String)

    @Volatile private var closed = false
    private var session: ActivitySession? = null
    private var nextSequence = 1L
    private var pending: Heartbeat? = null
    private var lastRevision: Long? = null
    private var lastAttemptNanos = 0L
    private var outstandingObservation: CompletableFuture<ActivitySnapshot>? = null
    private var retrySeconds = POLL_SECONDS

    fun start() { lane.execute(::publish) }

    // Bounded waits happen here, never on an owner or admission executor. The next turn is
    // scheduled only after this one completes, so reports cannot stack up behind transport.
    private fun publish() {
        if (closed) return
        var delay = POLL_SECONDS
        try {
            val current = session ?: backend.acquireActivity().get().also {
                session = it
                nextSequence = 1L
                lastRevision = null
            }
            // Keep the exact wire bytes only while owner-observed gameplay still matches.
            // Otherwise send a fresh snapshot with a gap, or reacquire if the token rotated.
            val observed = if (pending != null) try { observe() } catch (failure: Exception) {
                pending = null
                throw failure
            } else null
            if (observed != null && pending?.snapshot != observed) {
                skipObservation()
                if (session == null) return
            }
            val attempted = pending ?: run {
                if (lastRevision == coordinator.activityRevision &&
                    System.nanoTime() - lastAttemptNanos < TimeUnit.SECONDS.toNanos(current.heartbeatSeconds.toLong())) return
                val snapshot = observed ?: observe()
                check(snapshot.arrivals.size <= 512)
                val body = JsonObject().apply {
                    addProperty("generation", current.generation.toString())
                    addProperty("sequence", nextSequence.toString())
                    addProperty("freshnessToken", current.freshnessToken.toString())
                    add("active", JsonArray().apply {
                        for (arrival in snapshot.arrivals) add(JsonObject().apply {
                            addProperty("connectionId", arrival.connectionId.toString())
                            addProperty("serverId", arrival.serverId.toString())
                            addProperty("transferId", arrival.transferId.toString())
                            addProperty("arrivalSequence", arrival.sequence.toString())
                        })
                    })
                }.toString()
                // The payload contains only ASCII UUIDs, decimal strings, and JSON syntax.
                check(body.length <= 128 * 1024 && snapshot.revision == coordinator.activityRevision)
                Heartbeat(snapshot, body).also {
                    pending = it
                    lastAttemptNanos = System.nanoTime()
                }
            }
            if (closed) return
            if (attempted.snapshot.revision != coordinator.activityRevision) {
                skipObservation()
                return
            }
            val token = backend.publishActivity(attempted.body).get()
            session = ActivitySession(current.generation, current.heartbeatSeconds, token)
            pending = null
            lastRevision = attempted.snapshot.revision
            advanceSequence()
            retrySeconds = POLL_SECONDS
        } catch (failure: Exception) {
            if (closed) return
            retrySeconds = (retrySeconds * 2).coerceAtMost(60)
            delay = retrySeconds
            when (((failure as? ExecutionException)?.cause as? ActivityHttpStatus)?.status) {
                409 -> {
                    session = null
                    pending = null
                }
                403, 404 -> delay = 60
                400, 413 -> skipObservation()
                else -> {
                    // Ambiguous HTTP failure retains exact wire bytes for idempotent retry.
                    // Failed local observations instead leave a gap, cutting continuity.
                    if (pending == null) skipObservation()
                }
            }
        } finally {
            schedule(delay)
        }
    }

    private fun observe(): ActivitySnapshot {
        outstandingObservation?.let { expired ->
            // If an owner stalls, don't enqueue another batch behind the previous one.
            if (!expired.isDone) throw TimeoutException()
            outstandingObservation = null
        }
        val observation = coordinator.activitySnapshot()
        try {
            return observation.get(POLL_SECONDS, TimeUnit.SECONDS)
        } catch (failure: TimeoutException) {
            outstandingObservation = observation
            throw failure
        }
    }

    private fun skipObservation() {
        if (session == null) return
        pending = null
        lastRevision = null
        advanceSequence()
    }

    private fun advanceSequence() {
        if (nextSequence == Long.MAX_VALUE) session = null else nextSequence++
    }

    @Synchronized private fun schedule(delay: Long) {
        if (!closed) lane.schedule(::publish, delay, TimeUnit.SECONDS)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        lane.shutdownNow()
        transport.shutdown()
    }

    private companion object { const val POLL_SECONDS = 5L }
}
