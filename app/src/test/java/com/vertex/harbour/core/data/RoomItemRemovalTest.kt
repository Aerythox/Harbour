package com.vertex.harbour.core.data

import android.database.sqlite.SQLiteConstraintException
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.exec
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomItemRemovalTest {
    private lateinit var db: HarbourDatabase
    private lateinit var removal: RoomItemRemoval
    private val clock = Clock.fixed(Instant.ofEpochMilli(9_000), ZoneOffset.UTC)
    private val admin = User("c-adm", "Robin Torre", UserRole.Admin)
    private val ana = User("c-ana", "Ana Reyes", UserRole.Regular)

    @Before fun setUp() {
        db = TestDatabase.inMemory()
        db.addUser(admin); db.addUser(ana)
        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Available), productBarcode = "4800016644801")
        db.putItem(Item("i2", "INV-000002", "Saw", ItemStatus.Held, holder = ana))
        db.putItem(Item("i3", "INV-000003", "Tape", ItemStatus.Unverified, holder = ana))
        removal = RoomItemRemoval(db, clock)
    }

    @After fun tearDown() = db.close()

    @Test fun removeHidesTheItemQueuesTheOpAndAudits() = runBlocking {
        assertEquals(RemovalResult.Done, removal.remove("i1", "BROKEN", "  cracked  ", admin))

        val items = RoomItemRepository(db)
        assertEquals(ItemLookup.Removed("INV-000001"), items.lookup("INV-000001"))
        assertNull(items.findByCode("INV-000001"))
        assertEquals(ItemLookup.Unknown, items.lookup("4800016644801")) // its only unit is gone
        assertEquals(2, db.itemDao().counts().total)
        assertEquals(3, db.itemDao().all().size) // exports keep it

        val op = db.syncDao().unsent(10).single()
        assertEquals("ITEM_REMOVED", op.opType)
        val payload = JSONObject(op.payload)
        assertEquals("i1", payload.getString("item_id"))
        assertEquals("AVAILABLE", payload.getString("expected_status"))
        assertEquals("BROKEN", payload.getString("reason"))
        assertEquals("cracked", payload.getString("note"))
        assertEquals("ITEM_REMOVED", db.auditDao().latest("ITEM_REMOVED")?.eventType)

        val found = removal.find("INV-000001")!!
        assertEquals(Removal(9_000, "BROKEN", "cracked"), found.removed)
        assertEquals(RemovalResult.AlreadyInState, removal.remove("i1", "LOST", null, admin))
    }

    @Test fun restoreClearsRemovalAndQueuesTheOp() = runBlocking {
        removal.remove("i1", "LOST", null, admin)
        assertEquals(RemovalResult.Done, removal.restore("i1", admin))

        val item = db.itemDao().entity("i1")!!
        assertEquals(false, item.isDeleted)
        assertNull(item.deletedAt); assertNull(item.deletedReason); assertNull(item.deletedByUserId)
        assertTrue(RoomItemRepository(db).lookup("INV-000001") is ItemLookup.Found)
        assertEquals(listOf("ITEM_REMOVED", "ITEM_RESTORED"), db.syncDao().unsent(10).map { it.opType })
        assertEquals(RemovalResult.AlreadyInState, removal.restore("i1", admin))
    }

    @Test fun heldBeingReturnedAndOpenSessionItemsAreBlocked() = runBlocking {
        assertEquals(RemovalResult.Blocked(RemovalBlock.Held("Ana R.")), removal.remove("i2", "LOST", null, admin))
        assertEquals(RemovalBlock.Held("Ana R."), removal.find("INV-000002")?.block)
        assertEquals(RemovalResult.Blocked(RemovalBlock.BeingReturned), removal.remove("i3", "LOST", null, admin))

        db.exec(
            "INSERT INTO sessions (id, opener_user_id, device_id, status, opened_at, expires_at) " +
                "SELECT 's1', 'c-ana', id, 'OPEN', 0, 60000 FROM devices LIMIT 1",
        )
        db.exec(
            "INSERT INTO session_items (id, session_id, item_id, action, status_at_scan, prev_holder_user_id, scanned_at) " +
                "VALUES ('l1', 's1', 'i1', 'TAKE', 'AVAILABLE', NULL, 0)",
        )
        assertEquals(RemovalResult.Blocked(RemovalBlock.InOpenSession), removal.remove("i1", "LOST", null, admin))
        assertTrue(db.syncDao().unsent(10).isEmpty())
    }

    @Test fun rulesRefuseBadRemovals() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { removal.remove("i1", "OTHER", " ", admin) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { removal.remove("i1", "LOST", null, ana) } }

        removal.remove("i1", "RETIRED", null, admin)
        // The database itself refuses a removed item in a session, or a removed item that is held.
        db.exec(
            "INSERT INTO sessions (id, opener_user_id, device_id, status, opened_at, expires_at) " +
                "SELECT 's1', 'c-ana', id, 'OPEN', 0, 60000 FROM devices LIMIT 1",
        )
        assertThrows(SQLiteConstraintException::class.java) {
            db.exec(
                "INSERT INTO session_items (id, session_id, item_id, action, status_at_scan, prev_holder_user_id, scanned_at) " +
                    "VALUES ('l1', 's1', 'i1', 'TAKE', 'AVAILABLE', NULL, 0)",
            )
        }
        assertThrows(SQLiteConstraintException::class.java) {
            db.exec("UPDATE items SET status = 'HELD', holder_user_id = 'c-ana' WHERE id = 'i1'")
        }
        assertThrows(SQLiteConstraintException::class.java) {
            db.exec("UPDATE items SET is_deleted = 0 WHERE id = 'i1'") // details must be cleared too
        }
        Unit
    }
}
