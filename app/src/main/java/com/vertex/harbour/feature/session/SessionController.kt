package com.vertex.harbour.feature.session

import android.os.SystemClock
import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.ItemLookup
import com.vertex.harbour.core.data.ItemRepository
import com.vertex.harbour.core.data.SessionConflict
import com.vertex.harbour.core.data.SessionNotOpen
import com.vertex.harbour.core.data.SessionOutcome
import com.vertex.harbour.core.data.SessionRepository
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock

/**
 * One session, from the opening tap to its outcome. The draft is saved through [sessions] after
 * every change, so a killed app leaves an OPEN row that is expired on the next start.
 *
 * [nowMillis] is a monotonic clock that drives the countdown; changing the phone's time cannot
 * extend a session. [clock] only stamps the stored record.
 */
class SessionController(
    val sessionId: String,
    private val user: User,
    reader: CardReader,
    private val cards: CardRepository,
    private val items: ItemRepository,
    private val sessions: SessionRepository,
    scope: CoroutineScope,
    private val onTakeover: (User) -> Unit,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    /** Units registered under a store barcode, for the picker (ItemRegistry.productInfo). */
    private val productUnits: suspend (String) -> List<Item> = { emptyList() },
    private val clock: Clock = Clock.systemUTC(),
    /** The footer line (offline, waiting...), shown in the session header. */
    syncFooter: Flow<com.vertex.harbour.feature.idle.SyncFooter> = kotlinx.coroutines.flow.emptyFlow(),
) {
    private val _state = MutableStateFlow(SessionState(user))
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** The screen collects this only while it is visible. */
    val taps: Flow<CardUid> = reader.taps

    // This controller owns a child job, not the entire ViewModel scope.
    private val controllerJob = SupervisorJob(scope.coroutineContext[Job])
    private val controllerScope = CoroutineScope(scope.coroutineContext + controllerJob)

    // Only one session operation can modify state or perform its associated lookup/save at a time.
    private val operationMutex = Mutex()

    @Volatile
    private var closed = false

    private val deadline = nowMillis() + SESSION_SECONDS * 1000L
    private var lastScan: Pair<String, Long>? = null
    private var timer: Job? = null

    init {
        // Runs first under the lock, so every later action sees the session already open.
        launchLocked { openLocked() }
        controllerScope.launch { syncFooter.collect { footer -> _state.value = _state.value.copy(sync = footer) } }
    }

    /** Must be called while operationMutex is held. */
    private suspend fun openLocked() {
        val openedAt = clock.instant()
        try {
            sessions.open(sessionId, user, openedAt, openedAt.plusSeconds(SESSION_SECONDS.toLong()))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.value = _state.value.copy(phase = SessionPhase.OpenFailed)
            return
        }
        _state.value = _state.value.copy(phase = SessionPhase.Scanning)
        startTimer()
    }

    private fun startTimer() {
        timer = controllerScope.launch {
            while (isActive && !closed) {
                operationMutex.withLock {
                    if (closed) return@withLock

                    val current = _state.value
                    if (!current.isOpen()) return@withLock

                    val millisRemaining = deadline - nowMillis()

                    if (millisRemaining <= 0L) {
                        // Failed expiry saves are retried on the next timer iteration.
                        expireLocked()
                    } else {
                        val secondsRemaining = ((millisRemaining + 999L) / 1000L).toInt()
                        if (current.secondsLeft != secondsRemaining) {
                            _state.value = current.copy(secondsLeft = secondsRemaining)
                        }
                    }
                }

                if (closed || !_state.value.isOpen()) return@launch

                delay(TIMER_TICK_MILLIS)
            }
        }
    }

    /** Called by the camera or debug button with the raw scanned code. */
    fun onCodeScanned(raw: String) {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action
            if (_state.value.phase != SessionPhase.Scanning) return@action

            // Codes are matched exactly as printed: trimmed, case kept.
            val code = raw.trim()

            if (code.isEmpty()) {
                _state.value = _state.value.copy(notice = errorNotice("Not added: invalid item code"))
                return@action
            }

            // Any other code closes an open picker.
            if (_state.value.picker?.barcode != code) _state.value = _state.value.copy(picker = null)

            // Prevent repeated camera frames from processing the same barcode.
            val previous = lastScan
            if (
                previous != null &&
                previous.first == code &&
                receivedAt >= previous.second &&
                receivedAt - previous.second < SCAN_DEBOUNCE_MILLIS
            ) {
                return@action
            }

            val lookup = try {
                items.lookup(code)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    notice = errorNotice("Not added: couldn't look up this item. Scan it again."),
                )
                return@action
            }

            // State cannot change during the lookup because this operation holds the mutex.
            val current = _state.value
            if (closed || current.phase != SessionPhase.Scanning) return@action

            val item = when (lookup) {
                is ItemLookup.Found -> lookup.item
                is ItemLookup.StoreBarcode -> {
                    // A store barcode names a product, not one item: pick which unit (user, 2026-12-07).
                    lastScan = code to receivedAt
                    storeBarcodeLocked(code, receivedAt)
                    return@action
                }
                is ItemLookup.Removed -> {
                    lastScan = code to receivedAt
                    _state.value = current.copy(notice = errorNotice("This item was removed. Ask an admin."))
                    return@action
                }
                ItemLookup.Unknown -> {
                    lastScan = code to receivedAt
                    _state.value = current.copy(notice = errorNotice("Not added: unknown item $code"))
                    return@action
                }
            }

            addItemLocked(item, code, receivedAt)
        }
    }

    /**
     * Units of the product not yet on the list: none left says so, one is added straight away,
     * several open the picker. Units held by this user come first (likely returns), then available.
     */
    private suspend fun storeBarcodeLocked(barcode: String, receivedAt: Long) {
        val units = try {
            productUnits(barcode)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _state.value = _state.value.copy(notice = errorNotice("Not added: couldn't look up this item. Scan it again."))
            return
        }
        val current = _state.value
        if (closed || current.phase != SessionPhase.Scanning) return
        val listed = current.lines.map { it.item.id }.toSet()
        val open = units.filter { it.id !in listed }.sortedBy {
            when {
                it.holder?.id == user.id -> 0
                it.status == ItemStatus.Available -> 1
                else -> 2
            }
        }
        when {
            units.isEmpty() -> _state.value = current.copy(notice = errorNotice("Not added: unknown item $barcode"))
            open.isEmpty() -> _state.value = current.copy(
                notice = infoNotice(if (units.size == 1) "Already on your list" else "All ${units.size} of these are already on your list"),
            )
            open.size == 1 -> addItemLocked(open.single(), barcode, receivedAt)
            else -> _state.value = current.copy(picker = UnitPicker(barcode, open), notice = null)
        }
    }

    /** The picker's choice: added exactly as if its Harbour label had been scanned. */
    fun pickUnit(item: Item) {
        _state.value = _state.value.copy(picker = null)
        onCodeScanned(item.code)
    }

    fun dismissPicker() {
        _state.value = _state.value.copy(picker = null)
    }

    private suspend fun addItemLocked(item: Item, code: String, receivedAt: Long) {
        run action@{
            val current = _state.value
            val existing = current.lines.firstOrNull { it.item.id == item.id }
            if (existing != null) {
                lastScan = code to receivedAt
                // The camera re-sends a code while it is held up: repeating the newest line is
                // silent. An older line is confirmed again so the user knows it is on the list.
                if (current.lines.last().item.id != item.id) {
                    _state.value = current.copy(notice = noticeFor(existing))
                }
                return@action
            }

            val line = if (item.status == ItemStatus.Available) {
                SessionLine(item, LineAction.Take)
            } else {
                SessionLine(item, LineAction.Return, prevHolder = item.holder)
            }

            val newLines = current.lines + line
            if (!saveDraftLocked(newLines, "Not added: couldn't save this scan. Scan it again.")) return@action

            // Only debounce after a successful save, allowing immediate retries after errors.
            lastScan = code to receivedAt
            _state.value = _state.value.copy(lines = newLines, notice = noticeFor(line))
        }
    }

    /** Taking, Returning, or Warning for a return that needs a second look. */
    private fun noticeFor(line: SessionLine): Notice {
        // The code lets the person check it against the label (Sue, picker spec).
        val name = "${line.item.name} (${line.item.code})"
        if (line.action == LineAction.Take) return newNotice(NoticeKind.Taking, "Taking: $name")

        val holder = line.prevHolder
        return when {
            holder != null && holder.id != user.id ->
                newNotice(NoticeKind.Warning, "Returning: $name, held by ${holder.displayName}")
            line.item.status == ItemStatus.Unverified ->
                newNotice(NoticeKind.Warning, "Returning: $name, was unverified")
            line.item.status == ItemStatus.Missing ->
                newNotice(NoticeKind.Warning, "Returning: $name, was missing")
            else -> newNotice(NoticeKind.Returning, "Returning: $name")
        }
    }

    private var noticeSeq = 0L

    private fun newNotice(kind: NoticeKind, text: String, sticky: Boolean = false) =
        Notice(kind, text, ++noticeSeq, sticky)

    private fun errorNotice(text: String, sticky: Boolean = false) = newNotice(NoticeKind.Error, text, sticky)

    private fun infoNotice(text: String) = newNotice(NoticeKind.Info, text)

    fun remove(itemId: String) {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            if (current.phase != SessionPhase.Scanning) return@action

            val newLines = current.lines.filterNot { it.item.id == itemId }
            if (newLines.size == current.lines.size) return@action
            if (!saveDraftLocked(newLines, "Couldn't remove this item. Try again.")) return@action

            _state.value = _state.value.copy(lines = newLines, notice = null)
        }
    }

    /** Removes the lines a failed confirm reported as changed. Stays on review unless none are left. */
    fun removeConflicted() {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            if (current.phase != SessionPhase.Reviewing || current.conflictItemIds.isEmpty()) return@action

            val newLines = current.lines.filterNot { it.item.id in current.conflictItemIds }
            if (!saveDraftLocked(newLines, "Couldn't remove these items. Try again.")) return@action

            _state.value = if (newLines.isEmpty()) {
                _state.value.copy(
                    phase = SessionPhase.Scanning,
                    lines = newLines,
                    conflictItemIds = emptyList(),
                    notice = infoNotice("Scan at least one item"),
                )
            } else {
                _state.value.copy(lines = newLines, conflictItemIds = emptyList(), notice = null)
            }
        }
    }

    fun finish() {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            when {
                current.phase != SessionPhase.Scanning -> Unit
                current.lines.isEmpty() -> _state.value = current.copy(notice = infoNotice("Scan at least one item first"))
                else -> _state.value = current.copy(phase = SessionPhase.Reviewing, notice = null)
            }
        }
    }

    fun backToScanning() {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            if (current.phase == SessionPhase.Reviewing) {
                _state.value = current.copy(
                    phase = SessionPhase.Scanning,
                    conflictItemIds = emptyList(),
                    notice = null,
                )
            }
        }
    }

    fun onCardTapped(uid: CardUid) {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            if (!_state.value.isOpen()) return@action

            val result = try {
                cards.lookup(uid)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(notice = errorNotice("Couldn't verify this card. Tap it again."))
                return@action
            }

            val current = _state.value
            if (closed || !current.isOpen()) return@action

            when (result) {
                CardLookup.Unknown -> _state.value = current.copy(notice = errorNotice("This card isn't registered. Ask an admin to register it."))

                is CardLookup.Inactive -> _state.value = current.copy(notice = errorNotice("This card isn't active. Ask an admin."))

                is CardLookup.Paused -> _state.value = current.copy(notice = errorNotice("Harbour access is paused for this card. Ask an admin."))

                is CardLookup.Registered -> {
                    val tapped = result.user
                    when {
                        tapped.id != user.id ->
                            _state.value = current.copy(takeoverBy = tapped, notice = null)

                        current.phase == SessionPhase.Reviewing -> confirmLocked()

                        else -> _state.value = current.copy(
                            notice = infoNotice("Press Finish first, then tap your ID to confirm"),
                        )
                    }
                }
            }
        }
    }

    /**
     * Saves the session as cancelled: no item changes. The screen leaves only once the cancel is
     * stored; if it fails the session stays open with its timer, because an OPEN row would later
     * expire and give the user provisional custody of items they chose not to take.
     */
    fun cancel() {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            if (!current.isOpen()) return@action

            try {
                sessions.close(sessionId, SessionOutcome.Cancelled, clock.instant())
            } catch (error: CancellationException) {
                throw error
            } catch (_: SessionNotOpen) {
                endedByStoreLocked()
                return@action
            } catch (_: Exception) {
                _state.value = _state.value.copy(notice = errorNotice("Couldn't cancel. Try again."))
                return@action
            }

            timer?.cancel()
            _state.value = current.copy(
                phase = SessionPhase.Cancelled,
                takeoverBy = null,
                conflictItemIds = emptyList(),
                notice = null,
            )
        }
    }

    /** Must be called while operationMutex is held. */
    private suspend fun confirmLocked() {
        val current = _state.value
        if (current.phase != SessionPhase.Reviewing) return

        try {
            sessions.close(sessionId, SessionOutcome.Confirmed, clock.instant())
        } catch (error: CancellationException) {
            throw error
        } catch (conflict: SessionConflict) {
            val names = current.lines
                .filter { it.item.id in conflict.itemIds }
                .joinToString { it.item.name }
                .ifEmpty { "Some items" }
            _state.value = current.copy(
                conflictItemIds = conflict.itemIds,
                notice = errorNotice(
                    "$names changed after you scanned them. " +
                        "Remove them, then tap your ID to confirm the rest.",
                    sticky = true,
                ),
            )
            return
        } catch (_: SessionNotOpen) {
            endedByStoreLocked()
            return
        } catch (_: Exception) {
            _state.value = current.copy(
                notice = errorNotice("Couldn't save this session. Your items have not been confirmed. Try again."),
            )
            return
        }

        // Stop the countdown only after the repository confirms a successful save.
        timer?.cancel()

        _state.value = current.copy(
            phase = SessionPhase.Confirmed,
            takeoverBy = null,
            conflictItemIds = emptyList(),
            notice = null,
        )
    }

    /** Must be called while operationMutex is held. */
    private suspend fun expireLocked() {
        val current = _state.value
        if (!current.isOpen()) return

        try {
            sessions.close(sessionId, SessionOutcome.Expired, clock.instant())
        } catch (error: CancellationException) {
            throw error
        } catch (_: SessionNotOpen) {
            endedByStoreLocked()
            return
        } catch (_: Exception) {
            _state.value = current.copy(
                notice = newNotice(NoticeKind.Warning, "Couldn't save session expiry. Harbour will retry automatically."),
            )
            return
        }

        _state.value = current.copy(
            phase = SessionPhase.Expired,
            takeoverBy = null,
            conflictItemIds = emptyList(),
            secondsLeft = 0,
            notice = null,
        )
    }

    /**
     * Must be called while operationMutex is held. The store says this session is no longer open
     * (for example startup cleanup expired it). Show it as expired and write nothing more.
     */
    private fun endedByStoreLocked() {
        timer?.cancel()
        _state.value = _state.value.copy(
            phase = SessionPhase.Expired,
            takeoverBy = null,
            conflictItemIds = emptyList(),
            secondsLeft = 0,
            notice = null,
        )
    }

    /** Must be called while operationMutex is held. Returns false and shows [failureNotice] if not saved. */
    private suspend fun saveDraftLocked(lines: List<SessionLine>, failureNotice: String): Boolean {
        try {
            sessions.saveDraft(sessionId, lines)
        } catch (error: CancellationException) {
            throw error
        } catch (_: SessionNotOpen) {
            endedByStoreLocked()
            return false
        } catch (_: Exception) {
            _state.value = _state.value.copy(notice = errorNotice(failureNotice))
            return false
        }
        return true
    }

    /** Must be called while operationMutex is held. */
    private suspend fun expireIfPastDeadlineLocked(eventTime: Long): Boolean {
        if (eventTime < deadline) return false
        if (!_state.value.isOpen()) return false

        expireLocked()
        return true
    }

    fun declineTakeover() {
        val receivedAt = nowMillis()

        launchLocked action@{
            if (expireIfPastDeadlineLocked(receivedAt)) return@action

            val current = _state.value
            if (current.isOpen()) {
                _state.value = current.copy(takeoverBy = null)
            }
        }
    }

    /** The other person chose to expire this session and start their own. */
    fun acceptTakeover() {
        if (closed) return

        controllerScope.launch {
            var newcomer: User? = null

            operationMutex.withLock {
                if (closed) return@withLock

                val current = _state.value
                val pendingUser = current.takeoverBy ?: return@withLock
                if (!current.isOpen()) return@withLock

                expireLocked()

                if (_state.value.phase == SessionPhase.Expired) {
                    newcomer = pendingUser
                }
            }

            // Invoke navigation after releasing the lock.
            newcomer?.let(onTakeover)
        }
    }

    /**
     * Stops this controller without writing anything. Used after an outcome is saved, or when the
     * ViewModel goes away. To end an open session use [cancel].
     */
    fun close() {
        if (closed) return

        closed = true
        controllerJob.cancel()
    }

    private fun launchLocked(action: suspend () -> Unit) {
        if (closed) return

        controllerScope.launch {
            operationMutex.withLock {
                if (!closed) action()
            }
        }
    }

    private fun SessionState.isOpen(): Boolean =
        phase == SessionPhase.Scanning || phase == SessionPhase.Reviewing

    private companion object {
        const val TIMER_TICK_MILLIS = 250L
        const val SCAN_DEBOUNCE_MILLIS = 1_500L
    }
}
