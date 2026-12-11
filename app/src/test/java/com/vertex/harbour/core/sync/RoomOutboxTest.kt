package com.vertex.harbour.core.sync

import androidx.room.withTransaction
import com.vertex.harbour.core.data.RegisterResult
import com.vertex.harbour.core.data.RoomItemRegistry
import com.vertex.harbour.core.data.RoomSessionRepository
import com.vertex.harbour.core.data.SessionConflict
import com.vertex.harbour.core.data.SessionOutcome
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** The outbox pattern on the real database: every custody change queues its ops in the same commit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomOutboxTest {
    private lateinit var db: HarbourDatabase
    private val clock = Clock.fixed(Instant.ofEpochMilli(10_000), ZoneOffset.UTC)
    private val ana = User("c-ana", "Ana Reyes", UserRole.Regular)
    private val ben = User("c-ben", "Ben Cruz", UserRole.Regular)
    private val admin = User("c-adm", "Robin Torre", UserRole.Admin)
    private val printer = Item("i1", "INV-000001", "Label printer", ItemStatus.Available)
    private val drill = Item("i2", "INV-000002", "Drill", ItemStatus.Held, holder = ben)

    @Before fun setUp() {
        db = TestDatabase.inMemory()
        listOf(ana, ben, admin).forEach { db.addUser(it) }
        db.putItem(printer)
        db.putItem(drill)
    }

    @After fun tearDown() = db.close()

    private fun ops() = runBlocking { db.syncDao().from(1, 100) }

    @Test fun rebaseRenumbersUnsentOpsAfterTheServersLastAndLaterOpsFollow() = runBlocking {
        db.withTransaction {
            db.appendOp("A", "{}", null, 1, opId = "a")
            db.appendOp("B", "{}", null, 2, opId = "b")
        }
        RoomOutbox(db).rebase(afterSeq = 7)
        assertEquals(listOf("a" to 8L, "b" to 9L), db.syncDao().unsent(10).map { it.opId to it.seq })
        db.withTransaction { db.appendOp("C", "{}", null, 3, opId = "c") }
        assertEquals(10L, db.syncDao().unsent(10).last().seq)
    }

    @Test fun pulledItemsAreAddedAndUpdatedButNeverOverUnsentChanges() = runBlocking {
        val store = RoomItemStore(db)
        val riveter = RemoteItem("i7", "INV-000101", null, "Ingco Riveter", "HELD", "c-new", 1, 2, 3)
        val drillNow = RemoteItem("i2", "INV-000002", null, "Drill", "AVAILABLE", null, 1, 5, 5)

        db.withTransaction { db.appendOp("X", "{}", null, 1, opId = "x") } // an unsent change
        assertEquals(0, store.merge(listOf(riveter, drillNow), at = 50))
        assertEquals(null, db.itemDao().entityById("i7"))

        db.syncDao().setResult("x", "APPLIED", 60)
        assertEquals(2, store.merge(listOf(riveter, drillNow), at = 70))
        assertEquals("HELD", db.itemDao().entityById("i7")!!.status)
        assertEquals("Card holder", db.syncDao().user("c-new")!!.name) // placeholder for an unknown holder
        assertEquals("AVAILABLE", db.itemDao().entityById("i2")!!.status)
        assertEquals(0, store.merge(listOf(riveter, drillNow), at = 80)) // nothing new

        // Same code under another id is left alone, and one bad row doesn't stop the rest.
        val clash = RemoteItem("other", "INV-000101", null, "Clash", "AVAILABLE", null, 1, 1, 1)
        val bad = RemoteItem("i8", "INV-000108", null, "Bad", "HELD", null, 1, 1, 1) // HELD needs a holder
        val good = RemoteItem("i9", "INV-000109", null, "Good", "AVAILABLE", null, 1, 1, 1)
        assertEquals(1, store.merge(listOf(clash, bad, good), at = 90))
        val stored = listOf("other", "i8", "i9").map { db.itemDao().entityById(it)?.name }
        assertEquals(listOf(null, null, "Good"), stored)
    }

    @Test fun confirmQueuesSessionThenItemChangesInSeqOrder() = runBlocking {
        val repo = RoomSessionRepository(db, clock)
        val now = clock.instant()
        repo.open("s1", ana, now, now.plusSeconds(120))
        repo.saveDraft("s1", listOf(SessionLine(printer, LineAction.Take), SessionLine(drill, LineAction.Return, prevHolder = ben)))
        assertTrue("open and draft queue nothing", ops().isEmpty())

        repo.close("s1", SessionOutcome.Confirmed, now.plusSeconds(30))

        val ops = ops()
        assertEquals(listOf(1L, 2L, 3L), ops.map { it.seq })
        assertEquals(listOf("SESSION_RECORDED", "ITEM_CHANGED", "ITEM_CHANGED"), ops.map { it.opType })
        assertTrue(ops.all { it.actorCardholderId == "c-ana" && it.result == null })

        val session = JSONObject(ops[0].payload)
        assertEquals("CONFIRMED", session.getString("outcome"))
        assertEquals(2, session.getJSONArray("lines").length())

        val take = JSONObject(ops[1].payload)
        assertEquals("AVAILABLE", take.getString("expected_status"))
        assertEquals("HELD", take.getString("new_status"))
        assertEquals("c-ana", take.getString("new_holder"))
        val ret = JSONObject(ops[2].payload)
        assertEquals("c-ben", ret.getString("expected_holder"))
        assertEquals("AVAILABLE", ret.getString("new_status"))
        assertTrue(ret.isNull("new_holder"))
        assertEquals(4L, db.syncDao().state().nextSeq)
        assertEquals(3, db.syncDao().pendingCount().first())
    }

    @Test fun conflictOnConfirmQueuesNothing() = runBlocking {
        val repo = RoomSessionRepository(db, clock)
        val now = clock.instant()
        repo.open("s1", ana, now, now.plusSeconds(120))
        repo.saveDraft("s1", listOf(SessionLine(printer, LineAction.Take)))
        db.putItem(printer.copy(status = ItemStatus.Missing))
        runCatching { repo.close("s1", SessionOutcome.Confirmed, now) }.also { assertTrue(it.exceptionOrNull() is SessionConflict) }
        assertTrue(ops().isEmpty())
        assertEquals(1L, db.syncDao().state().nextSeq)
    }

    @Test fun expiryQueuesUnverifiedForTakesOnly() = runBlocking {
        val repo = RoomSessionRepository(db, clock)
        val now = clock.instant()
        repo.open("s1", ana, now, now.plusSeconds(120))
        repo.saveDraft("s1", listOf(SessionLine(printer, LineAction.Take), SessionLine(drill, LineAction.Return, prevHolder = ben)))
        repo.close("s1", SessionOutcome.Expired, now.plusSeconds(130))
        val ops = ops()
        assertEquals(listOf("SESSION_RECORDED", "ITEM_CHANGED"), ops.map { it.opType })
        assertEquals("EXPIRED", JSONObject(ops[0].payload).getString("outcome"))
        assertEquals("UNVERIFIED", JSONObject(ops[1].payload).getString("new_status"))
    }

    @Test fun cancelQueuesOnlyTheSessionRecord() = runBlocking {
        val repo = RoomSessionRepository(db, clock)
        val now = clock.instant()
        repo.open("s1", ana, now, now.plusSeconds(120))
        repo.close("s1", SessionOutcome.Cancelled, now)
        assertEquals(listOf("SESSION_RECORDED"), ops().map { it.opType })
    }

    @Test fun registerWithLeasedLabelsTakesTheNextNumberAndQueuesIt() = runBlocking {
        val registry = RoomItemRegistry(db, clock, useLeasedLabels = true)
        assertEquals(RegisterResult.NoLabels, registry.register("Tape", null, admin))
        assertTrue(ops().isEmpty())

        RoomLabelStore(db).add(LabelBlock("INV", 101, 102))
        val first = registry.register("Tape", "4800000000017", admin) as RegisterResult.Registered
        val second = registry.register("Tape", "4800000000017", admin) as RegisterResult.Registered
        assertEquals("INV-000101", first.item.code)
        assertEquals("INV-000102", second.item.code)
        assertEquals(RegisterResult.NoLabels, registry.register("Tape", null, admin))
        assertEquals(0L, RoomLabelStore(db).remaining())

        val op = ops().first()
        assertEquals("ITEM_REGISTERED", op.opType)
        assertEquals("c-adm", op.actorCardholderId)
        assertEquals("INV-000101", JSONObject(op.payload).getString("code"))
    }

    @Test fun resultsAreRecordedOnceAndLeaveThePendingCount() = runBlocking {
        db.withTransaction { db.appendOp("X", "{}", null, 1) }
        db.withTransaction { db.appendOp("X", "{}", null, 2) }
        val outbox = RoomOutbox(db)
        val (a, b) = outbox.unsent(10)
        outbox.recordResults(mapOf(a.opId to OpResult.APPLIED), 5)
        outbox.recordResults(mapOf(a.opId to OpResult.CONFLICT), 6) // ignored: results are final
        assertEquals(listOf(b.opId), outbox.unsent(10).map { it.opId })
        assertEquals("APPLIED", db.syncDao().from(1, 1).single().result)
        assertEquals(2, outbox.from(1, 10).size)
        assertEquals(1, outbox.pendingCount.first())
    }

    @Test fun appendOutsideATransactionIsRefused() = runBlocking {
        assertTrue(runCatching { db.appendOp("X", "{}", null, 1) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun cardCacheMirrorsPeopleAndExpiresCards() = runBlocking {
        val cache = RoomCardCache(db)
        cache.replaceAll(
            listOf(
                CachedCard("hash-a", "c-ana", "Ana R.", "Ana", "ADMIN", "ACTIVE", validUntil = 50_000),
                CachedCard("hash-new", "c-new", "Kai L.", "Kai", "USER", "ACTIVE", validUntil = 50_000),
            ),
            at = 20_000,
        )
        val dao = db.syncDao()
        assertEquals("ADMIN", dao.user("c-ana")!!.role)
        assertEquals("Ana R.", dao.user("c-ana")!!.displayName)
        assertEquals("Ana Reyes", dao.user("c-ana")!!.name) // local full name kept; new people get none
        assertEquals("Kai L.", dao.user("c-new")!!.name)
        assertEquals("c-new", dao.cachedUser(listOf("x", "hash-new"), now = 30_000)!!.id)
        assertNull(dao.cachedUser(listOf("hash-new"), now = 60_000))
        assertEquals(20_000L, dao.state().cardCacheAt)

        // A card missing from the next list stops working; its person stays for history.
        cache.replaceAll(listOf(CachedCard("hash-a", "c-ana", "Ana R.", "Ana", "USER", "ACTIVE", validUntil = 50_000)), at = 21_000)
        assertNull(dao.cachedUser(listOf("hash-new"), now = 30_000))
        assertEquals("USER", dao.user("c-ana")!!.role)
        assertEquals("Kai L.", dao.user("c-new")!!.displayName)
    }
}
