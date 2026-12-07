package com.vertex.harbour.feature.session

import android.app.Activity
import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.FakeSessionRepository
import com.vertex.harbour.core.data.InMemoryItemRepository
import com.vertex.harbour.core.data.InMemorySessionRepository
import com.vertex.harbour.core.data.InMemorySessionRepository.Status
import com.vertex.harbour.core.data.ItemLookup
import com.vertex.harbour.core.data.ItemRepository
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.nfc.NfcState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class SessionControllerTest {

    private val user = User("user-1", "Test Employee", UserRole.Regular)
    private val otherUser = User("user-2", "Other Employee", UserRole.Regular)

    private val openedAt: Instant = Instant.parse("2026-12-07T09:00:00Z")
    private val wallClock: Clock = Clock.fixed(openedAt, ZoneOffset.UTC)

    private val itemStore = InMemoryItemRepository(
        listOf(
            Item("i1", "INV-000001", "Cordless drill", ItemStatus.Available),
            Item("i2", "INV-000002", "Tape measure", ItemStatus.Available),
            Item("i3", "qr-lower-1", "Glue gun", ItemStatus.Available),
            Item("i4", "INV-000004", "Label printer", ItemStatus.Held, holder = otherUser),
        ),
    )
    private val items = HookedItems(itemStore)
    private val store = InMemorySessionRepository(itemStore, wallClock)
    private val sessions = FakeSessionRepository(store)
    private val monotonic = MutableMonotonicClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var takenOverBy: User? = null

    private val cards = object : CardRepository {
        override suspend fun lookup(uid: CardUid): CardLookup = when (uid.value) {
            "MY-CARD" -> CardLookup.Registered(user)
            "OTHER-CARD" -> CardLookup.Registered(otherUser)
            else -> CardLookup.Unknown
        }
    }

    private val controller by lazy { newController() }

    /** Store barcode -> its registered units, for the picker. */
    private val unitsByBarcode = mutableMapOf<String, List<Item>>()

    private fun newController() = SessionController(
        sessionId = SESSION_ID,
        user = user,
        reader = FakeCardReader(),
        cards = cards,
        items = items,
        sessions = sessions,
        scope = scope,
        onTakeover = { takenOverBy = it },
        nowMillis = { monotonic.now },
        clock = wallClock,
        productUnits = { barcode -> unitsByBarcode[barcode].orEmpty() },
    )

    private val state get() = controller.state.value
    private val stored get() = store.session(SESSION_ID)
    private fun storedLineIds() = stored!!.lines.map { it.line.item.id }
    private fun itemStatus(code: String) = runBlocking { itemStore.findByCode(code)!!.status }
    private fun itemHolderId(code: String) = runBlocking { itemStore.findByCode(code)!!.holder?.id }

    @After
    fun tearDown() {
        controller.close()
        scope.cancel()
    }

    // --- Opening ---

    @Test
    fun startOpensTheSessionInTheRepository() {
        assertEquals(SessionPhase.Scanning, state.phase)
        assertEquals(Status.Open, stored!!.status)
        assertEquals(user.id, stored!!.opener.id)
        assertEquals(openedAt, stored!!.openedAt)
        assertEquals(openedAt.plusSeconds(SESSION_SECONDS.toLong()), stored!!.expiresAt)
    }

    @Test
    fun failedOpenShowsOpenFailedAndSavesNothing() {
        sessions.failNextOpen()

        assertEquals(SessionPhase.OpenFailed, state.phase)
        assertNull(stored)

        controller.onCodeScanned("INV-000001")
        assertTrue(state.lines.isEmpty())
    }

    // --- Scanning and the draft ---

    @Test
    fun availableItemIsAddedToTakingListAndSavedAsDraft() {
        controller.onCodeScanned("INV-000001")

        assertEquals(listOf("i1"), state.taking.map { it.item.id })
        assertTrue(state.returning.isEmpty())
        assertEquals(listOf("i1"), storedLineIds())
        assertEquals(ItemStatus.Available, itemStatus("INV-000001")) // custody untouched
    }

    @Test
    fun repeatedScanDoesNotAddTheSameItemTwice() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000001")

        assertEquals(1, state.lines.size)
    }

    @Test
    fun holdingTheNewestItemUpIsSilent() {
        controller.onCodeScanned("INV-000001")
        val first = state.notice

        monotonic.now += 1_600L // past the debounce: the camera sends the code again
        controller.onCodeScanned("INV-000001")

        assertEquals(first, state.notice) // no new notice, so no beep or "Already scanned"
        assertEquals(1, state.lines.size)
    }

    @Test
    fun rescanningAnOlderItemConfirmsItAgain() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000002")
        val before = state.notice!!.id

        controller.onCodeScanned("INV-000001")

        assertEquals(NoticeKind.Taking, state.notice!!.kind)
        assertEquals("Taking: Cordless drill (INV-000001)", state.notice!!.text)
        assertTrue(state.notice!!.id != before)
        assertEquals(2, state.lines.size)
    }

    @Test
    fun noticeKindsMatchWhatHappened() {
        controller.onCodeScanned("INV-000001")
        assertEquals(NoticeKind.Taking, state.notice!!.kind)

        controller.onCodeScanned("INV-000004") // held by someone else
        assertEquals(NoticeKind.Warning, state.notice!!.kind)
        assertEquals("Returning: Label printer (INV-000004), held by Other Employee", state.notice!!.text)

        controller.onCodeScanned("NOPE-1")
        assertEquals(NoticeKind.Error, state.notice!!.kind)
        assertEquals("Not added: unknown item NOPE-1", state.notice!!.text)
    }

    @Test
    fun storeBarcodeWithOneUnitAddsItDirectly() {
        items.storeBarcodes = setOf(BARCODE)
        unitsByBarcode[BARCODE] = listOf(DRILL)

        controller.onCodeScanned(BARCODE)

        assertEquals(listOf("i1"), state.lines.map { it.item.id })
        assertNull(state.picker)
    }

    @Test
    fun storeBarcodeWithSeveralUnitsOpensThePickerAndThePickIsAdded() {
        items.storeBarcodes = setOf(BARCODE)
        unitsByBarcode[BARCODE] = listOf(DRILL, TAPE)

        controller.onCodeScanned(BARCODE)
        assertTrue(state.lines.isEmpty())
        assertEquals(listOf("i1", "i2"), state.picker!!.units.map { it.id })

        controller.pickUnit(state.picker!!.units[1])
        assertNull(state.picker)
        assertEquals(listOf("i2"), state.lines.map { it.item.id })

        // Units already on the list are left out next time: one left, so it is added directly.
        monotonic.now += 5_000
        controller.onCodeScanned(BARCODE)
        assertEquals(listOf("i2", "i1"), state.lines.map { it.item.id })

        monotonic.now += 5_000
        controller.onCodeScanned(BARCODE)
        assertEquals("All 2 of these are already on your list", state.notice!!.text)
    }

    @Test
    fun anotherCodeClosesThePicker() {
        items.storeBarcodes = setOf(BARCODE)
        unitsByBarcode[BARCODE] = listOf(DRILL, TAPE)

        controller.onCodeScanned(BARCODE)
        controller.onCodeScanned("INV-000004")

        assertNull(state.picker)
        assertEquals(listOf("i4"), state.lines.map { it.item.id })
    }

    @Test
    fun codesAreTrimmedButKeepTheirCase() {
        controller.onCodeScanned("  qr-lower-1 ")
        assertEquals(listOf("i3"), state.lines.map { it.item.id })

        controller.onCodeScanned("INV-000001".lowercase())
        assertEquals("Not added: unknown item inv-000001", state.notice?.text)
        assertEquals(1, state.lines.size)
    }

    @Test
    fun failedDraftSaveDoesNotAddTheLineAndAllowsAnImmediateRescan() {
        sessions.failNextSaveDraft()

        controller.onCodeScanned("INV-000001")

        assertTrue(state.lines.isEmpty())
        assertEquals("Not added: couldn't save this scan. Scan it again.", state.notice?.text)
        assertTrue(stored!!.lines.isEmpty())

        controller.onCodeScanned("INV-000001") // not swallowed by the debounce
        assertEquals(listOf("i1"), storedLineIds())
    }

    @Test
    fun removeUpdatesTheStoredDraft() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000002")

        controller.remove("i1")

        assertEquals(listOf("i2"), state.lines.map { it.item.id })
        assertEquals(listOf("i2"), storedLineIds())
    }

    @Test
    fun failedRemoveKeepsTheLine() {
        controller.onCodeScanned("INV-000001")
        sessions.failNextSaveDraft()

        controller.remove("i1")

        assertEquals(listOf("i1"), state.lines.map { it.item.id })
        assertEquals("Couldn't remove this item. Try again.", state.notice?.text)
    }

    @Test
    fun sessionExpiredByTheStoreShowsExpired() = runBlocking {
        assertEquals(SessionPhase.Scanning, state.phase) // opens the session first
        store.expireLeftovers(openedAt.plusSeconds(10)) // e.g. startup cleanup on another screen

        controller.onCodeScanned("INV-000001")

        assertEquals(SessionPhase.Expired, state.phase)
        assertTrue(state.lines.isEmpty())
    }

    // --- Confirming ---

    @Test
    fun ownCardConfirmsSessionAfterReview() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000004") // held by someone else: a return
        controller.finish()
        assertEquals(SessionPhase.Reviewing, state.phase)

        controller.onCardTapped(CardUid("MY-CARD"))

        assertEquals(SessionPhase.Confirmed, state.phase)
        assertEquals(Status.Confirmed, stored!!.status)
        assertEquals(ItemStatus.Held, itemStatus("INV-000001"))
        assertEquals(user.id, itemHolderId("INV-000001"))
        assertEquals(ItemStatus.Available, itemStatus("INV-000004"))
        assertTrue(
            store.auditLog().any { it.event == InMemorySessionRepository.AuditEvent.RETURNED_BY_OTHER },
        )
    }

    @Test
    fun failedConfirmationLeavesSessionInReviewingSoUserCanRetry() {
        controller.onCodeScanned("INV-000001")
        controller.finish()
        sessions.failNextClose()

        controller.onCardTapped(CardUid("MY-CARD"))

        assertEquals(SessionPhase.Reviewing, state.phase)
        assertTrue(state.notice!!.text.contains("Couldn't save"))
        assertEquals(Status.Open, stored!!.status)

        controller.onCardTapped(CardUid("MY-CARD"))

        assertEquals(SessionPhase.Confirmed, state.phase)
        assertEquals(Status.Confirmed, stored!!.status)
    }

    @Test
    fun confirmConflictStaysOnReviewAndNamesTheChangedItems() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000002")
        controller.finish()
        sessions.conflictOnNextConfirm(listOf("i1", "i2"))

        controller.onCardTapped(CardUid("MY-CARD"))

        assertEquals(SessionPhase.Reviewing, state.phase)
        assertEquals(listOf("i1", "i2"), state.conflictItemIds)
        assertEquals(
            "Cordless drill, Tape measure changed after you scanned them. " +
                    "Remove them, then tap your ID to confirm the rest.",
            state.notice?.text,
        )
        assertEquals(NoticeKind.Error, state.notice!!.kind)
        assertTrue(state.notice!!.sticky) // stays until removed, never fades
        assertEquals(Status.Open, stored!!.status)
    }

    @Test
    fun removeConflictedRemovesThoseLinesThenConfirmSucceeds() {
        controller.onCodeScanned("INV-000001")
        controller.onCodeScanned("INV-000002")
        controller.finish()
        sessions.conflictOnNextConfirm(listOf("i1"))
        controller.onCardTapped(CardUid("MY-CARD"))

        controller.removeConflicted()

        assertEquals(SessionPhase.Reviewing, state.phase)
        assertEquals(listOf("i2"), state.lines.map { it.item.id })
        assertEquals(listOf("i2"), storedLineIds())
        assertTrue(state.conflictItemIds.isEmpty())

        controller.onCardTapped(CardUid("MY-CARD"))

        assertEquals(SessionPhase.Confirmed, state.phase)
        assertEquals(ItemStatus.Available, itemStatus("INV-000001"))
        assertEquals(ItemStatus.Held, itemStatus("INV-000002"))
    }

    @Test
    fun removingEveryConflictedLineGoesBackToScanning() {
        controller.onCodeScanned("INV-000001")
        controller.finish()
        sessions.conflictOnNextConfirm(listOf("i1"))
        controller.onCardTapped(CardUid("MY-CARD"))

        controller.removeConflicted()

        assertEquals(SessionPhase.Scanning, state.phase)
        assertTrue(state.lines.isEmpty())
        assertEquals("Scan at least one item", state.notice?.text)
    }

    // --- Cancelling ---

    @Test
    fun cancelSavesTheSessionAsCancelledWithoutItemChanges() {
        controller.onCodeScanned("INV-000001")

        controller.cancel()

        assertEquals(SessionPhase.Cancelled, state.phase)
        assertEquals(Status.Cancelled, stored!!.status)
        assertEquals(ItemStatus.Available, itemStatus("INV-000001"))
    }

    @Test
    fun failedCancelStaysOpenAndCanBeRetried() {
        controller.onCodeScanned("INV-000001")
        sessions.failNextClose()

        controller.cancel()

        assertEquals(SessionPhase.Scanning, state.phase)
        assertEquals("Couldn't cancel. Try again.", state.notice?.text)
        assertEquals(Status.Open, stored!!.status)

        controller.cancel()

        assertEquals(SessionPhase.Cancelled, state.phase)
        assertEquals(Status.Cancelled, stored!!.status)
    }

    // --- Expiry and takeover ---

    @Test
    fun acceptingTakeoverExpiresCurrentSessionBeforeStartingNextUser() {
        controller.onCodeScanned("INV-000001")
        controller.onCardTapped(CardUid("OTHER-CARD"))
        assertEquals("user-2", state.takeoverBy?.id)

        controller.acceptTakeover()

        assertEquals(SessionPhase.Expired, state.phase)
        assertEquals("user-2", takenOverBy?.id)
        assertEquals(Status.Expired, stored!!.status)
        assertEquals(ItemStatus.Unverified, itemStatus("INV-000001"))
        assertEquals(user.id, itemHolderId("INV-000001"))
    }

    @Test
    fun scanAfterDeadlineExpiresSessionAndIsNotAdded() {
        controller // open at monotonic time 0
        monotonic.now = SESSION_SECONDS * 1000L + 1L

        controller.onCodeScanned("INV-000001")

        assertEquals(SessionPhase.Expired, state.phase)
        assertTrue(state.lines.isEmpty())
        assertEquals(Status.Expired, stored!!.status)
        assertEquals(ItemStatus.Available, itemStatus("INV-000001"))
    }

    @Test
    fun failedExpirySaveIsRetried() {
        controller.onCodeScanned("INV-000001")
        monotonic.now = SESSION_SECONDS * 1000L + 1L
        sessions.failNextClose()

        controller.onCodeScanned("INV-000002") // triggers expiry, which fails once
        assertEquals(SessionPhase.Scanning, state.phase)
        assertEquals(Status.Open, stored!!.status)

        controller.finish() // the next action past the deadline retries the expiry
        assertEquals(SessionPhase.Expired, state.phase)
        assertEquals(Status.Expired, stored!!.status)
    }

    @Test
    fun timelyScanFinishingAfterDeadlineIsIncludedInExpiry() = runBlocking {
        val lookupStarted = CompletableDeferred<Unit>()
        val finishLookup = CompletableDeferred<Unit>()
        items.beforeLookup = {
            lookupStarted.complete(Unit)
            finishLookup.await()
        }

        // The scan is received before the deadline. Its lookup is deliberately paused.
        controller.onCodeScanned("INV-000001")
        lookupStarted.await()

        // The lookup finishes after the deadline.
        monotonic.now = SESSION_SECONDS * 1000L + 1L
        items.beforeLookup = null
        finishLookup.complete(Unit)

        // The original scan was timely, so it remains part of the session.
        assertEquals(1, state.lines.size)
        assertEquals(SessionPhase.Scanning, state.phase)

        // A new scan received after the deadline triggers expiry.
        controller.onCodeScanned("INV-000002")

        assertEquals(SessionPhase.Expired, state.phase)
        assertEquals(listOf("i1"), storedLineIds())
        assertEquals(ItemStatus.Unverified, itemStatus("INV-000001"))
        assertEquals(user.id, itemHolderId("INV-000001"))
        assertEquals(ItemStatus.Available, itemStatus("INV-000002"))
    }

    private class MutableMonotonicClock(var now: Long = 0L)

    private class HookedItems(private val delegate: ItemRepository) : ItemRepository {
        var beforeLookup: (suspend () -> Unit)? = null

        /** Codes that are known store barcodes rather than Harbour labels. */
        var storeBarcodes: Set<String> = emptySet()

        override suspend fun findByCode(code: String): Item? {
            beforeLookup?.invoke()
            return delegate.findByCode(code)
        }

        override suspend fun lookup(code: String): ItemLookup =
            if (code in storeBarcodes) ItemLookup.StoreBarcode(units = 1) else super.lookup(code)
    }

    private class FakeCardReader : CardReader {
        override val state: StateFlow<NfcState> = MutableStateFlow(NfcState.Ready)
        override val taps: Flow<CardUid> = emptyFlow()
        override fun start(activity: Activity) = Unit
        override fun stop(activity: Activity) = Unit
    }

    private companion object {
        const val BARCODE = "4800016644801"
        val DRILL = Item("i1", "INV-000001", "Cordless drill", ItemStatus.Available)
        val TAPE = Item("i2", "INV-000002", "Tape measure", ItemStatus.Available)
        const val SESSION_ID = "test-session"
    }
}
