package com.LZAlien.lASVCPlugin.gateway

import java.util.IdentityHashMap
import java.util.UUID

/** Object identity keeps a reconnect separate even if its name/UUID equals the old player. */
class ConnectionTransfers<C : Any> {
    private class State(val connectionId: UUID = UUID.randomUUID(), var sequence: Long = 0)
    private val states = IdentityHashMap<C, State>()

    data class Ticket<C>(
        val connection: C,
        val localConnectionId: UUID,
        val transferId: UUID,
        val sequence: Long,
        val target: String,
    )

    @Synchronized
    fun begin(connection: C, target: String): Ticket<C> {
        val state = states.getOrPut(connection) { State() }
        state.sequence = Math.incrementExact(state.sequence)
        return Ticket(connection, state.connectionId, UUID.randomUUID(), state.sequence, target)
    }

    @Synchronized
    fun isCurrent(ticket: Ticket<C>): Boolean = states[ticket.connection]?.let {
        it.connectionId == ticket.localConnectionId && it.sequence == ticket.sequence
    } ?: false

    /** Prevent a newer operation/disconnect racing the check-and-apply step. Never perform I/O here. */
    @Synchronized
    fun applyIfCurrent(ticket: Ticket<C>, action: () -> Unit): Boolean {
        if (!isCurrent(ticket)) return false
        action()
        return true
    }

    @Synchronized
    fun end(connection: C) {
        states.remove(connection)
    }

    @Synchronized
    fun clear() = states.clear()
}
