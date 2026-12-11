package com.vertex.harbour.feature.connect

import com.vertex.harbour.core.security.DirectusConnection
import com.vertex.harbour.core.sync.SyncStatus
import com.vertex.harbour.core.sync.direct.ConnectionCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up addresses and keys only. */
class ConnectControllerTest {
    private class FakePort(var answer: ConnectionCheck = ConnectionCheck.OK) : ConnectionPort {
        override val status = MutableStateFlow(SyncStatus())
        override val connected = MutableStateFlow(false)
        override val pending = MutableStateFlow(0)
        var saved: DirectusConnection? = null
        var syncs = 0
        override fun savedUrl() = saved?.baseUrl
        override suspend fun check(connection: DirectusConnection) = answer
        override fun connect(connection: DirectusConnection) { saved = connection; connected.value = true }
        override fun disconnect() { saved = null; connected.value = false }
        override fun syncNow() { syncs++ }
    }

    private fun controller(port: FakePort) = ConnectController(port, CoroutineScope(Dispatchers.Unconfined), onBack = {})

    @Test fun aGoodAddressAndKeyAreSavedAndTheKeyLeavesTheScreen() {
        val port = FakePort()
        val c = controller(port)
        assertFalse(c.state.value.canConnect)

        c.urlChange(" https://example.test/ ")
        c.tokenChange(" k-123 ")
        c.connect()

        assertEquals(DirectusConnection("https://example.test", "k-123"), port.saved)
        val s = c.state.value
        assertTrue(s.connected); assertEquals("", s.token); assertEquals("https://example.test", s.url); assertNull(s.error)
    }

    @Test fun changeAddressKeepsTheOldConnectionUntilANewOnePasses() {
        val port = FakePort()
        val c = controller(port)
        c.urlChange("http://old-name.test"); c.tokenChange("k-1"); c.connect()

        port.status.value = SyncStatus(offline = true, unreachable = "Can't find the server address")
        assertEquals("Can't find the server address", c.state.value.problem)

        c.changeAddress()
        assertTrue(c.state.value.editing)
        assertEquals("http://old-name.test", c.state.value.url)
        assertEquals("", c.state.value.token)

        port.answer = ConnectionCheck.UNKNOWN_HOST
        c.urlChange("http://new-name.test"); c.tokenChange("k-2"); c.connect()
        assertTrue(c.state.value.error!!.startsWith("Can't find the server address"))
        assertEquals("http://old-name.test", port.saved?.baseUrl) // nothing replaced

        c.cancelChange()
        assertFalse(c.state.value.editing)
        assertEquals("http://old-name.test", c.state.value.url)

        port.answer = ConnectionCheck.OK
        c.changeAddress(); c.urlChange("http://new-ip.test"); c.tokenChange("k-2"); c.connect()
        assertEquals("http://new-ip.test", port.saved?.baseUrl)
        assertFalse(c.state.value.editing)
    }

    @Test fun failedChecksSaveNothingAndExplain() {
        val port = FakePort(ConnectionCheck.REFUSED)
        val c = controller(port)
        c.urlChange("https://example.test"); c.tokenChange("wrong")
        c.connect()
        assertNull(port.saved)
        assertEquals("That key wasn't accepted.", c.state.value.error)
        assertEquals("wrong", c.state.value.token) // kept so it can be fixed

        port.answer = ConnectionCheck.NOT_SET_UP
        c.connect()
        assertEquals("This phone isn't set up in Harbour's database yet. Ask whoever manages Harbour.", c.state.value.error)
    }

    @Test fun statusProblemsShowOnlyWhileConnectedAndDisconnectForgets() {
        val port = FakePort()
        val c = controller(port)
        c.urlChange("https://example.test"); c.tokenChange("k"); c.connect()

        port.pending.value = 3
        port.status.value = SyncStatus(lastSyncAt = 42, needsAdmin = "This phone isn't accepted by the database (401).", revoked = true)
        assertEquals(3, c.state.value.waiting)
        assertEquals(42L, c.state.value.lastSyncAt)
        assertEquals("This phone isn't accepted by the database (401).", c.state.value.problem)

        c.syncNow()
        assertEquals(1, port.syncs)
        c.disconnect()
        assertFalse(c.state.value.connected)
        assertNull(c.state.value.problem)
        c.syncNow()
        assertEquals(1, port.syncs)
    }
}
