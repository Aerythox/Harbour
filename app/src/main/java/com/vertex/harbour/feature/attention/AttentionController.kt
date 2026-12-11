package com.vertex.harbour.feature.attention

import com.vertex.harbour.core.data.ExpiredSessions
import com.vertex.harbour.core.data.Resolution
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Needs attention, phone side. Until the Harbour server is live this lists the phone's own
 * expired sessions ([AttentionState.online] false); server conflicts join it with the sync client.
 */
class AttentionController(
    private val admin: User,
    private val expired: ExpiredSessions,
    private val scope: CoroutineScope,
    private val onBack: () -> Unit,
) : AttentionActions {
    private val _state = MutableStateFlow(AttentionState(online = false))
    val state: StateFlow<AttentionState> = _state.asStateFlow()

    init { load() }

    private fun load() {
        scope.launch {
            _state.value = try {
                val entries = expired.list().map { s ->
                    AttentionEntry.ExpiredSession(
                        id = s.sessionId,
                        holderName = s.opener.displayName,
                        expiredAt = s.expiredAt,
                        items = s.items.map { "${it.name} (${it.code})" },
                    )
                }
                _state.value.copy(loading = false, entries = entries, error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value.copy(loading = false, error = "Couldn't load the list. Try again.")
            }
        }
    }

    override fun resolveSession(sessionId: String, resolution: SessionResolution) {
        if (_state.value.busyId != null) return
        _state.value = _state.value.copy(busyId = sessionId, error = null)
        scope.launch {
            _state.value = try {
                expired.resolve(sessionId, Resolution.valueOf(resolution.name), admin)
                // Resolved now or by someone before us: either way it leaves the list.
                _state.value.copy(busyId = null, entries = _state.value.entries.filterNot { it.id == sessionId })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value.copy(busyId = null, error = "Couldn't save that. Try again.")
            }
        }
    }

    /** Conflicts come from the server; none can exist on this phone alone. */
    override fun resolveConflict(opId: String, choice: ConflictChoice) = Unit

    override fun retry() {
        _state.value = _state.value.copy(loading = true, error = null)
        load()
    }

    override fun back() = onBack()
}
