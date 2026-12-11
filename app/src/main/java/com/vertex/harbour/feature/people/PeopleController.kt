package com.vertex.harbour.feature.people

import com.vertex.harbour.core.data.PeopleDirectory
import com.vertex.harbour.core.data.PersonChange
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Admin People, phone side. Until the Harbour server is live it lists people on this phone by
 * short name ([PeopleState.online] false: "Connect to search by full name").
 */
class PeopleController(
    private val admin: User,
    private val directory: PeopleDirectory,
    private val scope: CoroutineScope,
    private val onBack: () -> Unit,
    private val searchDelayMillis: Long = 250,
) : PeopleActions {
    private val _state = MutableStateFlow(PeopleState(online = false, loading = true))
    val state: StateFlow<PeopleState> = _state.asStateFlow()
    private var searchJob: Job? = null

    init { search(immediately = true) }

    override fun queryChange(text: String) {
        _state.value = _state.value.copy(query = text)
        search(immediately = false)
    }

    private fun search(immediately: Boolean) {
        searchJob?.cancel()
        searchJob = scope.launch {
            if (!immediately) delay(searchDelayMillis) // typing: wait for a pause
            _state.value = _state.value.copy(loading = true)
            _state.value = try {
                _state.value.copy(loading = false, people = rows(), error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value.copy(loading = false, error = "Couldn't load people. Try again.")
            }
        }
    }

    private suspend fun rows(): List<PersonRow> {
        val admins = directory.activeAdminCount()
        return directory.search(_state.value.query).map { p ->
            PersonRow(
                id = p.user.id,
                displayName = p.user.displayName,
                fullName = null,
                department = null,
                role = p.user.role,
                active = p.active,
                holdsItems = p.holdsItems,
                isLastAdmin = p.user.role == UserRole.Admin && p.active && admins <= 1,
            )
        }
    }

    override fun setRole(personId: String, role: UserRole) {
        val row = row(personId) ?: return
        save(personId, role, row.active)
    }

    override fun setActive(personId: String, active: Boolean) {
        val row = row(personId) ?: return
        if (!active && row.holdsItems > 0) {
            _state.value = _state.value.copy(confirm = PendingDeactivate(personId, row.displayName, row.holdsItems))
            return
        }
        save(personId, row.role, active)
    }

    override fun confirmDeactivate() {
        val pending = _state.value.confirm ?: return
        _state.value = _state.value.copy(confirm = null)
        val row = row(pending.personId) ?: return
        save(pending.personId, row.role, active = false)
    }

    override fun dismissDeactivate() {
        _state.value = _state.value.copy(confirm = null)
    }

    override fun back() = onBack()

    private fun row(id: String) = _state.value.people.firstOrNull { it.id == id }

    private fun save(personId: String, role: UserRole, active: Boolean) {
        if (_state.value.busyId != null) return
        _state.value = _state.value.copy(busyId = personId, error = null)
        scope.launch {
            _state.value = try {
                when (directory.set(personId, role, active, admin)) {
                    PersonChange.Saved -> _state.value.copy(busyId = null, people = rows())
                    PersonChange.LastAdmin -> _state.value.copy(busyId = null, error = "The only admin. Make someone else admin first.")
                    PersonChange.NotFound -> _state.value.copy(busyId = null, people = rows())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value.copy(busyId = null, error = "Couldn't save that. Try again.")
            }
        }
    }
}
