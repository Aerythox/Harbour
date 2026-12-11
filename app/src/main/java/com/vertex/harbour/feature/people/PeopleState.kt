package com.vertex.harbour.feature.people

import com.vertex.harbour.core.model.UserRole

/**
 * Admin "People": role and active toggle only (SERVER.md "Phone admin"). Search by full name is
 * online only and never cached; offline the list is short names from the card list, with
 * "Connect to search by full name." ([online] false).
 */
data class PeopleState(
    val query: String = "",
    val online: Boolean = true,
    val loading: Boolean = false,
    val people: List<PersonRow> = emptyList(),
    /** The person whose change is being saved: disable their controls. */
    val busyId: String? = null,
    /** Asking before switching off someone who still holds items. */
    val confirm: PendingDeactivate? = null,
    val error: String? = null,
)

data class PersonRow(
    val id: String,
    /** Short name ("Mark G."). */
    val displayName: String,
    /** Online only, never stored: null offline. */
    val fullName: String?,
    val department: String?,
    val role: UserRole,
    val active: Boolean,
    /** Items currently held or unverified under this person. */
    val holdsItems: Int,
    /** The last active admin can't be demoted or switched off: disable those controls. */
    val isLastAdmin: Boolean,
)

data class PendingDeactivate(val personId: String, val displayName: String, val holdsItems: Int)

/** What PeopleScreen calls. */
interface PeopleActions {
    fun queryChange(text: String)
    fun setRole(personId: String, role: UserRole)
    /** Switching off someone with items opens [PeopleState.confirm] first. */
    fun setActive(personId: String, active: Boolean)
    fun confirmDeactivate()
    fun dismissDeactivate()
    fun back()
}
