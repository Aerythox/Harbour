package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import java.io.IOException
import java.time.Instant

/**
 * Wraps a real [SessionRepository] and fails on demand. Each failure fires once.
 * Temporary until Moe's FakeSessionRepository lands.
 */
class FakeSessionRepository(private val delegate: SessionRepository) : SessionRepository {

    private var openFailure: Exception? = null
    private var saveDraftFailure: Exception? = null
    private var closeFailure: Exception? = null
    private var confirmConflict: List<String>? = null

    fun failNextOpen(error: Exception = IOException("Simulated I/O failure")) { openFailure = error }
    fun failNextSaveDraft(error: Exception = IOException("Simulated I/O failure")) { saveDraftFailure = error }
    fun failNextClose(error: Exception = IOException("Simulated I/O failure")) { closeFailure = error }
    fun conflictOnNextConfirm(itemIds: List<String>) { confirmConflict = itemIds }

    override suspend fun open(sessionId: String, opener: User, openedAt: Instant, expiresAt: Instant) {
        openFailure?.let { openFailure = null; throw it }
        delegate.open(sessionId, opener, openedAt, expiresAt)
    }

    override suspend fun saveDraft(sessionId: String, lines: List<SessionLine>) {
        saveDraftFailure?.let { saveDraftFailure = null; throw it }
        delegate.saveDraft(sessionId, lines)
    }

    override suspend fun close(sessionId: String, outcome: SessionOutcome, at: Instant) {
        closeFailure?.let { closeFailure = null; throw it }
        if (outcome == SessionOutcome.Confirmed) {
            confirmConflict?.let { confirmConflict = null; throw SessionConflict(it) }
        }
        delegate.close(sessionId, outcome, at)
    }

    override suspend fun expireLeftovers(now: Instant): Int = delegate.expireLeftovers(now)
}
