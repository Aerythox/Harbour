package com.vertex.harbour.core.sync

import androidx.room.withTransaction
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackfillTest {
    private lateinit var db: HarbourDatabase
    private val ana = User("c-ana", "Ana Reyes", UserRole.Regular)

    @Before fun setUp() {
        db = TestDatabase.inMemory()
        db.addUser(ana)
        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Held, holder = ana), at = 100)
        db.putItem(Item("i2", "INV-000002", "Saw", ItemStatus.Available), at = 200)
    }

    @After fun tearDown() = db.close()

    @Test fun itemsWithoutARegisterOpAreQueuedOnceWithTheirState() = runBlocking {
        // i2 was registered after sync existed: it already has its op.
        db.withTransaction { db.appendOp(OpPayloads.ITEM_REGISTERED, OpPayloads.itemRegistered("i2", "INV-000002", "Saw", null), "c-ana", 200) }

        assertEquals(1, db.backfillItems(at = 1_000))
        val op = db.syncDao().unsent(10).last()
        val p = JSONObject(op.payload)
        assertEquals("i1", p.getString("item_id"))
        assertEquals("HELD", p.getString("status"))
        assertEquals("c-ana", p.getString("holder_cardholder_id"))
        assertEquals(true, p.getBoolean("backfill"))
        assertEquals(100L, op.occurredAt)
        assertEquals(null, op.actorCardholderId)

        assertEquals(0, db.backfillItems(at = 2_000))
        assertEquals(2, db.syncDao().unsent(10).size)
        // Once per database: an item that arrives later (e.g. pulled from Directus) is never sent back.
        db.putItem(com.vertex.harbour.core.model.Item("i9", "INV-000009", "Pulled", com.vertex.harbour.core.model.ItemStatus.Available))
        assertEquals(0, db.backfillItems(at = 3_000))
        assertEquals(0L, db.syncDao().localLabelHigh())
    }
}
