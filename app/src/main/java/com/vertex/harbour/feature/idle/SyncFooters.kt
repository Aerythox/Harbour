package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.sync.SyncStatus

/** One place that turns sync facts into the footer line Idle and Session show. */
object SyncFooters {
    fun of(connected: Boolean, online: Boolean, status: SyncStatus, pending: Int): SyncFooter = when {
        !connected -> SyncFooter.NotConnected
        status.revoked -> SyncFooter.Revoked(pending)
        status.needsAdmin != null -> SyncFooter.NeedsAdmin(pending, status.needsAdmin)
        // No network, or the last try couldn't reach Directus.
        !online || status.offline -> SyncFooter.Offline(pending)
        pending > 0 -> SyncFooter.Waiting(pending)
        else -> SyncFooter.Synced(status.lastSyncAt)
    }

    /** Before the card list has loaded once, nobody can sign in: show First run. */
    fun cards(cardCacheAt: Long?, connected: Boolean, online: Boolean, unreachable: String? = null): CardListState =
        if (cardCacheAt != null) CardListState.Ready
        else CardListState.FirstRun(connecting = connected && online, problem = unreachable.takeIf { connected && online })
}
