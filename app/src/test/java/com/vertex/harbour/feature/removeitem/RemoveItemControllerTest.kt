package com.vertex.harbour.feature.removeitem

import com.vertex.harbour.core.data.ItemRemoval
import com.vertex.harbour.core.data.ListedItem
import com.vertex.harbour.core.data.RemovableItem
import com.vertex.harbour.core.data.Removal
import com.vertex.harbour.core.data.RemovalBlock
import com.vertex.harbour.core.data.RemovalResult
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoveItemControllerTest {
    private val admin = User("c-adm", "Robin Torre", UserRole.Admin)

    private class FakeRemoval : ItemRemoval {
        val items = mutableMapOf<String, RemovableItem>()
        val calls = mutableListOf<String>()
        var fail = false
        val listed = MutableStateFlow<List<ListedItem>>(emptyList())

        override fun items() = listed

        override suspend fun find(code: String) = items[code]

        override suspend fun remove(itemId: String, reason: String, note: String?, admin: User): RemovalResult {
            if (fail) error("disk")
            calls += "remove $itemId $reason ${note.orEmpty()}"
            val code = items.values.first { it.id == itemId }.code
            items[code] = items.getValue(code).copy(removed = Removal(1, reason, note))
            return RemovalResult.Done
        }

        override suspend fun restore(itemId: String, admin: User): RemovalResult {
            calls += "restore $itemId"
            return RemovalResult.Done
        }
    }

    private fun item(code: String, block: RemovalBlock? = null, removed: Removal? = null) =
        RemovableItem("id-$code", code, "Drill", "AVAILABLE", block, removed)

    private fun controller(fake: FakeRemoval, onBack: () -> Unit = {}) =
        RemoveItemController(admin, fake, CoroutineScope(Dispatchers.Unconfined), onBack, autoResetMillis = 50)

    @Test fun removeNeedsAReasonAndANoteForOtherThenReturnsToTheList() = runBlocking {
        val fake = FakeRemoval().apply { items["INV-000001"] = item("INV-000001") }
        val c = controller(fake)

        c.pick(" INV-000001 ")
        assertEquals(RemoveItemState.Confirm("INV-000001", "Drill", "AVAILABLE"), c.state.value)
        c.remove() // no reason yet
        assertTrue(fake.calls.isEmpty())

        c.pickReason(RemoveReason.OTHER)
        assertFalse((c.state.value as RemoveItemState.Confirm).canRemove)
        c.noteChange("x".repeat(250))
        assertEquals(200, (c.state.value as RemoveItemState.Confirm).note.length)
        c.noteChange("water damage")
        c.remove()

        withTimeout(5_000) { c.state.first { it is RemoveItemState.Removed } }
        assertEquals(listOf("remove id-INV-000001 OTHER water damage"), fake.calls)
        withTimeout(5_000) { c.state.first { it is RemoveItemState.ItemList } }
        Unit
    }

    @Test fun blockedRemovedAndUnknownCodesShowTheirState() = runBlocking {
        val fake = FakeRemoval().apply {
            items["INV-000002"] = item("INV-000002", block = RemovalBlock.Held("Ana R."))
            items["INV-000003"] = item("INV-000003", removed = Removal(7, "LOST", null))
        }
        val c = controller(fake)

        c.pick("INV-000002")
        assertEquals(RemoveItemState.Blocked("INV-000002", "Drill", BlockReason.HeldBy("Ana R.")), c.state.value)
        c.pick("INV-000003") // ignored outside the list
        assertTrue(c.state.value is RemoveItemState.Blocked)

        c.scanAnother()
        c.pick("INV-000003")
        assertEquals(RemoveItemState.AlreadyRemoved("INV-000003", "Drill", 7, RemoveReason.LOST, null), c.state.value)
        c.restore()
        withTimeout(5_000) { c.state.first { it == RemoveItemState.Restored("INV-000003") } }
        assertEquals(listOf("restore id-INV-000003"), fake.calls)

        withTimeout(5_000) { c.state.first { it is RemoveItemState.ItemList } }
        c.pick("INV-999999")
        assertEquals(RemoveItemState.NotFound("INV-999999"), c.state.value)
    }

    @Test fun theListSplitsKeptAndRemovedItemsAndFiltersByNameOrCode() {
        val fake = FakeRemoval()
        val c = controller(fake)
        // The fake list already has a value (empty), so it isn't loading; the real one loads from Room.
        assertTrue((c.state.value as RemoveItemState.ItemList).items.isEmpty())

        fake.listed.value = listOf(
            ListedItem("INV-000002", "Drill", "HELD", "Ana R.", removed = false),
            ListedItem("QR-77", "Projector", "AVAILABLE", null, removed = false),
            ListedItem("INV-000003", "Saw", "AVAILABLE", null, removed = true),
        )
        val all = c.state.value as RemoveItemState.ItemList
        assertFalse(all.loading)
        assertEquals(
            listOf(RemoveListItem("INV-000002", "Drill", "Held by Ana R.", false), RemoveListItem("QR-77", "Projector", "Available", false)),
            all.items,
        )
        assertEquals(listOf(RemoveListItem("INV-000003", "Saw", "Unavailable", true)), all.removedItems)

        c.queryChange("qr-7")
        assertEquals(listOf("QR-77"), (c.state.value as RemoveItemState.ItemList).items.map { it.code })
        c.queryChange("saw")
        val sawOnly = c.state.value as RemoveItemState.ItemList
        assertTrue(sawOnly.items.isEmpty())
        assertEquals("saw", sawOnly.query)
        assertEquals(1, sawOnly.removedItems.size)
    }

    @Test fun aFailedRemoveKeepsTheChoicesAndShowsAnError() = runBlocking {
        val fake = FakeRemoval().apply { items["INV-000001"] = item("INV-000001"); fail = true }
        var backs = 0
        val c = controller(fake) { backs++ }

        c.pick("INV-000001")
        c.pickReason(RemoveReason.LOST)
        c.remove()
        val s = c.state.value as RemoveItemState.Confirm
        assertEquals(RemoveReason.LOST, s.reason)
        assertFalse(s.busy)
        assertEquals("Couldn't remove the item. Try again.", s.error)

        c.back()
        assertEquals(1, backs)
    }
}
