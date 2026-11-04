package com.LZAlien.lASVCPlugin.gateway

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConnectionTransfersTest {
    @Test
    fun `later transfer invalidates an earlier response even for the same target`() {
        val ledger = ConnectionTransfers<Any>()
        val connection = Any()
        val first = ledger.begin(connection, "survival")
        val second = ledger.begin(connection, "survival")
        assertFalse(ledger.isCurrent(first))
        assertTrue(ledger.isCurrent(second))
        assertNotEquals(first.transferId, second.transferId)
        assertEquals(first.localConnectionId, second.localConnectionId)
    }

    @Test
    fun `equal identity reconnect cannot receive old connection result`() {
        data class PlayerIdentity(val uuid: String)
        val ledger = ConnectionTransfers<PlayerIdentity>()
        val oldConnection = PlayerIdentity("same-uuid")
        val reconnect = PlayerIdentity("same-uuid")
        val old = ledger.begin(oldConnection, "a")
        ledger.end(oldConnection)
        val current = ledger.begin(reconnect, "a")
        assertFalse(ledger.isCurrent(old))
        assertTrue(ledger.isCurrent(current))
        assertNotEquals(old.localConnectionId, current.localConnectionId)
        ledger.clear()
        assertFalse(ledger.isCurrent(current))
    }
}
