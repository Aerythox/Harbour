package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The [SessionRepository] contract agreed by Moe and Bradley (2026-12-07). Every implementation
 * runs these same cases through a subclass that supplies the hooks below.
 */
abstract class SessionRepositoryContract {

    /** A stored session, as the tests need to see it. Status is the database value, e.g. "OPEN". */
    data class StoredView(
        val status: String,
        val openerId: String,
        val expiresAt: Instant,
        val closedAt: Instant?,
        val confirmedAt: Instant?,
        /** item id to scanned_at, in scan order. */
        val lines: List<Pair<String, Instant>>,
    )

    data class AuditView(val sessionId: String?, val event: String, val details: Map<String, String>)

    protected val opener = User("u1", "Opener", UserRole.Regular)
    protected val other = User("u2", "Other", UserRole.Regular)

    protected val drill = Item("i1", "INV-000001", "Cordless drill", ItemStatus.Available)
    protected val tape = Item("i2", "INV-000002", "Tape measure", ItemStatus.Available)
    protected val printer = Item("i3", "INV-000003", "Label printer", ItemStatus.Held, holder = other)

    protected val t0: Instant = Instant.parse("2026-12-07T09:00:00Z")
    protected val clock = MutableClock(t0)

    // Hooks for each implementation.
    protected abstract val repo: SessionRepository
    /** Build the repository; runs before the users and items are seeded. */
    protected open fun setUp() {}
    protected abstract fun seedUsers(vararg users: User)
    /** Insert [item], or overwrite the stored item with the same id. */
    protected abstract fun putItem(item: Item)
    protected abstract fun itemNow(item: Item): Item
    protected abstract fun stored(sessionId: String): StoredView?
    protected abstract fun audit(): List<AuditView>

    @Before
    fun setUpContract() {
        setUp()
        seedUsers(opener, other)
        listOf(drill, tape, printer).forEach(::putItem)
    }

    private fun take(item: Item) = SessionLine(item, LineAction.Take)
    private fun giveBack(item: Item) = SessionLine(item, LineAction.Return, prevHolder = item.holder)
    private fun status(item: Item) = itemNow(item).status
    private fun holderId(item: Item) = itemNow(item).holder?.id
    private fun events(sessionId: String) = audit().filter { it.sessionId == sessionId }.map { it.event }

    private fun openSession(id: String = "s1", by: User = opener) = runBlocking {
        repo.open(id, by, t0, t0.plusSeconds(180))
    }

    @Test
    fun openStoresAnOpenSession() {
        openSession()

        val stored = stored("s1")!!
        assertEquals("OPEN", stored.status)
        assertEquals("u1", stored.openerId)
        assertEquals(t0.plusSeconds(180), stored.expiresAt)
        assertEquals(listOf("SESSION_OPENED"), events("s1"))
    }

    @Test
    fun openExpiresAnOrphanedOpenSessionFirst() = runBlocking {
        openSession("old")
        repo.saveDraft("old", listOf(take(drill)))

        repo.open("new", other, t0.plusSeconds(60), t0.plusSeconds(240))

        assertEquals("EXPIRED", stored("old")!!.status)
        assertEquals("OPEN", stored("new")!!.status)
        assertEquals(ItemStatus.Unverified, status(drill))
        assertEquals("u1", holderId(drill))
        val expiry = audit().single { it.sessionId == "old" && it.event == "SESSION_EXPIRED" }
        assertEquals("ORPHAN_ON_OPEN", expiry.details["trigger"])
    }

    @Test
    fun expireLeftoversUsesNowEvenBeforeExpiresAt() = runBlocking {
        openSession()
        val restart = t0.plusSeconds(30) // restarted before the 3 minutes were up

        assertEquals(1, repo.expireLeftovers(restart))

        val stored = stored("s1")!!
        assertEquals("EXPIRED", stored.status)
        assertEquals(restart, stored.closedAt)
        val expiry = audit().single { it.event == "SESSION_EXPIRED" }
        assertEquals("ORPHAN_ON_START", expiry.details["trigger"])
        assertEquals(0, repo.expireLeftovers(restart))
    }

    @Test
    fun expiryMakesTakesUnverifiedAndLeavesReturnsUnchanged() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill), giveBack(printer)))

        repo.close("s1", SessionOutcome.Expired, t0.plusSeconds(180))

        assertEquals(ItemStatus.Unverified, status(drill))
        assertEquals("u1", holderId(drill))
        assertEquals(ItemStatus.Held, status(printer))
        assertEquals("u2", holderId(printer))
        val expiry = audit().single { it.event == "SESSION_EXPIRED" }
        assertEquals("CLOSE", expiry.details["trigger"])
    }

    @Test
    fun expirySkipsATakeWhoseItemIsNoLongerAvailable() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill), take(tape)))
        putItem(drill.copy(status = ItemStatus.Held, holder = other)) // changed after scan

        repo.close("s1", SessionOutcome.Expired, t0.plusSeconds(180))

        assertEquals("EXPIRED", stored("s1")!!.status)
        assertEquals("u2", holderId(drill)) // untouched
        assertEquals(ItemStatus.Unverified, status(tape))
        val skipped = audit().single { it.event == "EXPIRE_ITEM_SKIPPED" }
        assertEquals("i1", skipped.details["itemId"])
    }

    @Test
    fun confirmAppliesCustodyAndLogsReturnByOther() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill), giveBack(printer)))

        repo.close("s1", SessionOutcome.Confirmed, t0.plusSeconds(90))

        assertEquals(ItemStatus.Held, status(drill))
        assertEquals("u1", holderId(drill))
        assertEquals(ItemStatus.Available, status(printer))
        assertEquals(null, holderId(printer))
        val stored = stored("s1")!!
        assertEquals("CONFIRMED", stored.status)
        assertEquals(t0.plusSeconds(90), stored.confirmedAt)
        assertEquals(t0.plusSeconds(90), stored.closedAt)
        val returned = audit().single { it.event == "RETURNED_BY_OTHER" }
        assertEquals("u2", returned.details["prevHolderId"])
    }

    @Test
    fun confirmConflictOnChangedTakeChangesNothing() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill), take(tape)))
        putItem(drill.copy(status = ItemStatus.Missing))

        try {
            repo.close("s1", SessionOutcome.Confirmed, t0.plusSeconds(90))
            fail("Expected SessionConflict")
        } catch (conflict: SessionConflict) {
            assertEquals(listOf("i1"), conflict.itemIds)
        }

        assertEquals("OPEN", stored("s1")!!.status)
        assertEquals(ItemStatus.Available, status(tape)) // not half-applied
    }

    @Test
    fun confirmConflictOnReturnWhoseHolderChanged() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(giveBack(printer)))
        putItem(printer.copy(holder = opener)) // same status, different holder

        try {
            repo.close("s1", SessionOutcome.Confirmed, t0.plusSeconds(90))
            fail("Expected SessionConflict")
        } catch (conflict: SessionConflict) {
            assertEquals(listOf("i3"), conflict.itemIds)
        }
    }

    @Test
    fun closeIsIdempotentForTheSameOutcome() = runBlocking {
        openSession()
        repo.close("s1", SessionOutcome.Expired, t0.plusSeconds(180))

        repo.close("s1", SessionOutcome.Expired, t0.plusSeconds(181)) // retry: no error

        assertEquals(t0.plusSeconds(180), stored("s1")!!.closedAt)
        assertEquals(1, events("s1").count { it == "SESSION_EXPIRED" })
    }

    @Test
    fun closeWithADifferentOutcomeThrowsSessionNotOpen() = runBlocking {
        openSession()
        repo.close("s1", SessionOutcome.Cancelled, t0.plusSeconds(10))

        try {
            repo.close("s1", SessionOutcome.Confirmed, t0.plusSeconds(20))
            fail("Expected SessionNotOpen")
        } catch (_: SessionNotOpen) {
        }
    }

    @Test
    fun cancelChangesNoItems() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill), giveBack(printer)))

        repo.close("s1", SessionOutcome.Cancelled, t0.plusSeconds(10))

        assertEquals("CANCELLED", stored("s1")!!.status)
        assertEquals(ItemStatus.Available, status(drill))
        assertEquals("u2", holderId(printer))
        assertTrue("SESSION_CANCELLED" in events("s1"))
    }

    @Test
    fun saveDraftKeepsScannedAtOfLinesAlreadyStored() = runBlocking {
        openSession()
        repo.saveDraft("s1", listOf(take(drill)))
        clock.now = t0.plusSeconds(30)

        repo.saveDraft("s1", listOf(take(drill), take(tape)))

        val lines = stored("s1")!!.lines.toMap()
        assertEquals(t0, lines["i1"])
        assertEquals(t0.plusSeconds(30), lines["i2"])

        repo.saveDraft("s1", listOf(take(tape))) // removal
        assertEquals(listOf("i2"), stored("s1")!!.lines.map { it.first })
    }

    @Test
    fun saveDraftOnAClosedSessionThrowsSessionNotOpen() = runBlocking {
        openSession()
        repo.expireLeftovers(t0.plusSeconds(5))

        try {
            repo.saveDraft("s1", listOf(take(drill)))
            fail("Expected SessionNotOpen")
        } catch (_: SessionNotOpen) {
        }
    }
}

/** A clock tests can move. */
class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = now
}
