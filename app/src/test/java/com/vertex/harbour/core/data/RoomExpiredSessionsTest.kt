package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.feature.attention.AttentionController
import com.vertex.harbour.feature.attention.AttentionEntry
import com.vertex.harbour.feature.attention.SessionResolution
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class RoomExpiredSessionsTest {
    private lateinit var db: HarbourDatabase
    private lateinit var expired: RoomExpiredSessions
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_000_000), ZoneOffset.UTC)
    private val ana = User("c-ana", "Ana Reyes", UserRole.Regular)
    private val admin = User("c-adm", "Robin Torre", UserRole.Admin)
    private val printer = Item("i1", "INV-000001", "Label printer", ItemStatus.Available)
    private val drill = Item("i2", "INV-000002", "Drill", ItemStatus.Available)

    @Before fun setUp() = runBlocking {
        db = TestDatabase.inMemory()
        db.addUser(ana); db.addUser(admin)
        db.putItem(printer); db.putItem(drill)
        expired = RoomExpiredSessions(db, clock)
        val repo = RoomSessionRepository(db, clock)
        val t = clock.instant()
        repo.open("s1", ana, t, t.plusSeconds(180))
        repo.saveDraft("s1", listOf(SessionLine(printer, LineAction.Take), SessionLine(drill, LineAction.Take)))
        repo.close("s1", SessionOutcome.Expired, t.plusSeconds(181))
    }

    @After fun tearDown() = db.close()

    private fun item(id: String) = runBlocking { db.itemDao().entity(id)!! }

    @Test fun listsTheExpiredSessionWithItsUnverifiedItems() = runBlocking {
        val view = expired.list().single()
        assertEquals("Ana R.", view.opener.displayName)
        assertEquals(listOf("i1", "i2"), view.items.map { it.id })
        assertEquals(1, expired.count.first())
    }

    @Test fun scannedBackItemsAreLeftAlone() = runBlocking {
        db.putItem(drill.copy(status = ItemStatus.Available)) // returned in a later session
        assertTrue(expired.resolve("s1", Resolution.MISSING, admin))
        assertEquals("MISSING", item("i1").status)
        assertEquals("AVAILABLE", item("i2").status)
    }

    @Test fun confirmGivesThemToTheOpenerAndQueuesTheResolution() = runBlocking {
        assertTrue(expired.resolve("s1", Resolution.CONFIRMED, admin))
        assertEquals("HELD", item("i1").status)
        assertEquals("c-ana", item("i1").holderUserId)
        val s = db.sessionDao().session("s1")!!
        assertEquals("CONFIRMED", s.status)
        assertEquals("c-adm", s.resolvedByUserId)
        assertTrue(expired.list().isEmpty())

        val op = db.syncDao().unsent(100).last()
        assertEquals("SESSION_RESOLVE", op.opType)
        assertEquals("c-adm", op.actorCardholderId)
        val payload = JSONObject(op.payload)
        assertEquals("CONFIRMED", payload.getString("resolution"))
        assertEquals("UNVERIFIED", payload.getJSONArray("items").getJSONObject(0).getString("expected_status"))
    }

    @Test fun restoreMakesThemAvailableAndKeepsTheSessionExpired() = runBlocking {
        assertTrue(expired.resolve("s1", Resolution.RESTORED, admin))
        assertEquals("AVAILABLE", item("i1").status)
        assertEquals(null, item("i1").holderUserId)
        assertEquals("EXPIRED", db.sessionDao().session("s1")!!.status)
        assertFalse("second resolve changes nothing", expired.resolve("s1", Resolution.MISSING, admin))
        assertEquals("AVAILABLE", item("i1").status)
    }

    @Test fun controllerListsAndRemovesResolvedEntries() = runBlocking {
        val controller = AttentionController(admin, expired, CoroutineScope(Dispatchers.Unconfined), onBack = {})
        // Room works on its own thread: wait for the state instead of reading it at once.
        val loaded = withTimeout(5_000) { controller.state.first { !it.loading } }
        val entry = loaded.entries.single() as AttentionEntry.ExpiredSession
        assertEquals("Ana R.", entry.holderName)
        assertEquals(listOf("Label printer (INV-000001)", "Drill (INV-000002)"), entry.items)
        controller.resolveSession("s1", SessionResolution.RESTORED)
        val done = withTimeout(5_000) { controller.state.first { it.busyId == null && it.entries.isEmpty() } }
        assertEquals(null, done.error)
    }
}
