package com.LZAlien.lASVCPlugin.gateway.login

import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer

/** Bounded, single-flight confirmation reads. All native effects remain on the exact channel owner. */
class ConfirmationPoller(
    private val core: LoginCoordinator,
    interval: Duration,
    private val maximumConnections: Int,
    private val confirmed: BiConsumer<LoginChannel, LoginView>,
) : AutoCloseable {
    private class Entry(val channel: LoginChannel) { var reading = false }
    private val entries = mutableMapOf<UUID, Entry>()
    private var closed = false
    private val scheduler = Executors.newSingleThreadScheduledExecutor { action ->
        Thread(action, "laslog-confirmation-read").apply { isDaemon = true }
    }

    init {
        require(interval.toMillis() > 0 && maximumConnections > 0)
        scheduler.scheduleWithFixedDelay(::tick, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS)
    }

    @Synchronized fun track(channel: LoginChannel): Boolean {
        if (closed) return false
        entries[channel.nativeHandle]?.let { return it.channel === channel }
        if (entries.size >= maximumConnections) return false
        entries[channel.nativeHandle] = Entry(channel)
        return true
    }

    @Synchronized fun untrack(channel: LoginChannel) {
        if (entries[channel.nativeHandle]?.channel === channel) entries.remove(channel.nativeHandle)
    }

    private fun tick() {
        val selected = synchronized(this) {
            if (closed) return
            entries.values.filter { !it.reading }.onEach { it.reading = true }
        }
        for (entry in selected) {
            core.refreshConfirmation(entry.channel).whenComplete { _, _ ->
                // A failed HTTP read is not a denial. Snapshot also removes detached/expired owners.
                core.snapshot(entry.channel).whenCompleteAsync({ view, failure ->
                    val notify = synchronized(this) {
                        if (closed || entries[entry.channel.nativeHandle] !== entry) false
                        else if (failure != null || view.phase == LoginPhase.ENDED) {
                            entries.remove(entry.channel.nativeHandle); false
                        } else if (view.phase == LoginPhase.IDENTITY_CONFIRMED) {
                            entries.remove(entry.channel.nativeHandle); true
                        } else { entry.reading = false; false }
                    }
                    if (notify && entry.channel.isOwnerThread() && entry.channel.isActive() && entry.channel.isRegistered()) {
                        confirmed.accept(entry.channel, view)
                    }
                }, entry.channel.owner)
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        entries.clear()
        scheduler.shutdownNow()
    }
}
