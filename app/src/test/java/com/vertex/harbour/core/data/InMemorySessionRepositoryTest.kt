package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User

/** The session contract against the temporary in-memory store (debug and controller tests). */
class InMemorySessionRepositoryTest : SessionRepositoryContract() {

    private val items = InMemoryItemRepository(emptyList())
    private val store = InMemorySessionRepository(items, clock)
    override val repo: SessionRepository get() = store

    override fun seedUsers(vararg users: User) = Unit // users are not stored in memory

    override fun putItem(item: Item) = items.put(item)

    override fun itemNow(item: Item): Item = items.current(item.code)!!

    override fun stored(sessionId: String): StoredView? = store.session(sessionId)?.let { s ->
        StoredView(
            status = s.status.name.uppercase(),
            openerId = s.opener.id,
            expiresAt = s.expiresAt,
            closedAt = s.closedAt,
            confirmedAt = s.confirmedAt,
            lines = s.lines.map { it.line.item.id to it.scannedAt },
        )
    }

    override fun audit(): List<AuditView> = store.auditLog().map { AuditView(it.sessionId, it.event.name, it.details) }
}
