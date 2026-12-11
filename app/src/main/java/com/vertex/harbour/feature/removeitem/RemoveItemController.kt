package com.vertex.harbour.feature.removeitem

import com.vertex.harbour.core.data.ItemRemoval
import com.vertex.harbour.core.data.ListedItem
import com.vertex.harbour.core.data.RemovableItem
import com.vertex.harbour.core.data.RemovalBlock
import com.vertex.harbour.core.data.RemovalResult
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Admin "Remove an item": pick an item from the list (no camera, user 2026-12-11), then remove
 * (with a reason) or restore. One action runs at a time; picks while one runs are ignored.
 */
class RemoveItemController(
    private val admin: User,
    private val removal: ItemRemoval,
    private val scope: CoroutineScope,
    private val onBack: () -> Unit,
    private val autoResetMillis: Long = RemoveItemState.AUTO_RESET_MS,
) : RemoveItemActions {
    private val _state = MutableStateFlow<RemoveItemState>(RemoveItemState.ItemList())
    val state: StateFlow<RemoveItemState> = _state.asStateFlow()

    private var job: Job? = null
    /** The item on screen (Confirm, Blocked or AlreadyRemoved). */
    private var current: RemovableItem? = null

    /** The latest full list and filter, kept while another state is on screen. */
    private var all: List<ListedItem> = emptyList()
    private var query = ""
    private var loaded = false
    private var loadError: String? = null

    private val watch: Job = scope.launch {
        removal.items()
            .catch { loadError = "Couldn't load the items."; showListIfOpen() }
            .collect {
                all = it
                loaded = true
                loadError = null
                showListIfOpen()
            }
    }

    override fun queryChange(text: String) {
        if (_state.value !is RemoveItemState.ItemList) return
        query = text
        _state.value = listState()
    }

    override fun pick(code: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty() || _state.value !is RemoveItemState.ItemList || job?.isActive == true) return
        job = scope.launch {
            // A failed local read is rare; staying on the list lets the admin simply tap again.
            val item = try {
                removal.find(trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch
            }
            show(item, trimmed)
        }
    }

    private fun show(item: RemovableItem?, code: String) {
        current = item
        _state.value = when {
            item == null -> RemoveItemState.NotFound(code)
            item.removed != null -> RemoveItemState.AlreadyRemoved(
                code = item.code,
                name = item.name,
                removedAt = item.removed.at,
                reason = reasonOf(item.removed.reason),
                note = item.removed.note,
            )
            item.block != null -> RemoveItemState.Blocked(item.code, item.name, blockOf(item.block))
            else -> RemoveItemState.Confirm(item.code, item.name, item.status)
        }
    }

    override fun pickReason(reason: RemoveReason) {
        val s = _state.value as? RemoveItemState.Confirm ?: return
        if (!s.busy) _state.value = s.copy(reason = reason, error = null)
    }

    override fun noteChange(text: String) {
        val s = _state.value as? RemoveItemState.Confirm ?: return
        if (!s.busy) _state.value = s.copy(note = text.take(RemoveItemState.NOTE_MAX), error = null)
    }

    override fun remove() {
        val s = _state.value as? RemoveItemState.Confirm ?: return
        val item = current ?: return
        val reason = s.reason ?: return
        if (!s.canRemove || job?.isActive == true) return
        _state.value = s.copy(busy = true, error = null)
        job = scope.launch {
            val result = attempt { removal.remove(item.id, reason.name, s.note, admin) }
            when (result) {
                RemovalResult.Done -> done(RemoveItemState.Removed(item.code))
                is RemovalResult.Blocked -> _state.value = RemoveItemState.Blocked(item.code, item.name, blockOf(result.why))
                // Changed underneath us (or failed): show what is true now.
                RemovalResult.AlreadyInState, RemovalResult.NotFound -> refresh(item.code)
                null -> _state.value = s.copy(busy = false, error = "Couldn't remove the item. Try again.")
            }
        }
    }

    override fun restore() {
        val s = _state.value as? RemoveItemState.AlreadyRemoved ?: return
        val item = current ?: return
        if (s.busy || job?.isActive == true) return
        _state.value = s.copy(busy = true, error = null)
        job = scope.launch {
            when (attempt { removal.restore(item.id, admin) }) {
                RemovalResult.Done -> done(RemoveItemState.Restored(item.code))
                RemovalResult.AlreadyInState, RemovalResult.NotFound, is RemovalResult.Blocked -> refresh(item.code)
                null -> _state.value = s.copy(busy = false, error = "Couldn't restore the item. Try again.")
            }
        }
    }

    /** Back to the list, keeping the search. */
    override fun scanAnother() {
        job?.cancel()
        current = null
        _state.value = listState()
    }

    override fun back() {
        job?.cancel()
        watch.cancel()
        onBack()
    }

    /** Shows [finished], then goes back to the list by itself. */
    private suspend fun done(finished: RemoveItemState) {
        current = null
        _state.value = finished
        delay(autoResetMillis)
        if (_state.value == finished) _state.value = listState()
    }

    private fun showListIfOpen() {
        if (_state.value is RemoveItemState.ItemList) _state.value = listState()
    }

    private fun listState(): RemoveItemState.ItemList {
        val q = query.trim()
        val shown = all.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.code.contains(q, ignoreCase = true) }
            .map { RemoveListItem(it.code, it.name, statusText(it), it.removed) }
        return RemoveItemState.ItemList(
            query = query,
            loading = !loaded && loadError == null,
            items = shown.filterNot { it.removed },
            removedItems = shown.filter { it.removed },
            error = loadError,
        )
    }

    private fun statusText(item: ListedItem): String = when {
        item.removed -> "Unavailable"
        item.status == "HELD" -> item.holderName?.let { "Held by $it" } ?: "Held"
        item.status == "UNVERIFIED" -> "Being returned"
        item.status == "MISSING" -> "Missing"
        else -> "Available"
    }

    private suspend fun refresh(code: String) {
        val item = try { removal.find(code) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        show(item, code)
    }

    private suspend fun attempt(block: suspend () -> RemovalResult): RemovalResult? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun blockOf(block: RemovalBlock): BlockReason = when (block) {
        is RemovalBlock.Held -> BlockReason.HeldBy(block.displayName)
        RemovalBlock.BeingReturned -> BlockReason.BeingReturned
        RemovalBlock.InOpenSession -> BlockReason.InOpenSession
    }

    private fun reasonOf(stored: String): RemoveReason =
        RemoveReason.entries.firstOrNull { it.name == stored } ?: RemoveReason.OTHER
}
