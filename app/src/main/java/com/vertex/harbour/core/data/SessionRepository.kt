package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import java.time.Instant

// Contract agreed between Moe (data) and Bradley (app) on 2026-12-07.
// Moe owns the implementations; change this file only through him.

enum class SessionOutcome { Confirmed, Expired, Cancelled }

sealed class SessionStoreException(message: String) : Exception(message)

/** Only from close(Confirmed). Nothing was saved; the session is still OPEN. */
class SessionConflict(val itemIds: List<String>) : SessionStoreException("Items changed since scan: $itemIds")

/** The session is not OPEN (already closed, or expired by open() or expireLeftovers). */
class SessionNotOpen(val sessionId: String) : SessionStoreException("Session $sessionId is not open")

interface SessionRepository {
    /**
     * In one transaction: expires every OPEN session on this device (any opener, any expiresAt; an
     * OPEN row here is always orphaned, because the app closes the old session before opening a new
     * one), then inserts this one as OPEN. A stale row can never lock the device.
     */
    suspend fun open(sessionId: String, opener: User, openedAt: Instant, expiresAt: Instant)

    /**
     * Makes the stored draft equal to [lines]: adds new ones and deletes removed ones. Lines already
     * stored keep their scanned_at. It also stores each line's item status at scan time (from
     * line.item.status) and prevHolder. Throws [SessionNotOpen].
     */
    suspend fun saveDraft(sessionId: String, lines: List<SessionLine>)

    /**
     * Reads lines from the stored draft; there is no lines parameter. One transaction; sets
     * closed_at = [at].
     *  - Confirmed: every line must still match its status at scan time (and, for returns, its
     *    holder), else [SessionConflict] and nothing changes.
     *  - Expired: never conflicts. A take whose item is no longer AVAILABLE is skipped and gets an
     *    EXPIRE_ITEM_SKIPPED audit row; the rest are saved. Returns change nothing.
     *  - Cancelled: no item changes.
     *
     * Idempotent: if the session is already closed with the same outcome, it returns normally.
     * Already closed with a different outcome: throws [SessionNotOpen].
     * It can still throw ordinary I/O exceptions, so callers retry Expired.
     */
    suspend fun close(sessionId: String, outcome: SessionOutcome, at: Instant)

    /** Expires every OPEN session, with closed_at = [now]. Makes no assumption that closed_at > expires_at. Returns the count. */
    suspend fun expireLeftovers(now: Instant): Int
}
