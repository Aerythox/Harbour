package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.sync.SyncStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncFootersTest {
    private val ok = SyncStatus(lastSyncAt = 7)

    @Test fun theFooterFollowsConnectionNetworkAndQueue() {
        assertEquals(SyncFooter.NotConnected, SyncFooters.of(false, true, ok, 0))
        assertEquals(SyncFooter.Offline(2), SyncFooters.of(true, false, ok, 2)) // Wi-Fi off
        assertEquals(SyncFooter.Offline(0), SyncFooters.of(true, true, ok.copy(offline = true), 0)) // Directus unreachable
        assertEquals(SyncFooter.Waiting(3), SyncFooters.of(true, true, ok, 3))
        assertEquals(SyncFooter.Synced(7), SyncFooters.of(true, true, ok, 0))
        assertEquals(SyncFooter.Revoked(1), SyncFooters.of(true, true, ok.copy(revoked = true, needsAdmin = "x"), 1))
        assertEquals(SyncFooter.NeedsAdmin(1, "x"), SyncFooters.of(true, true, ok.copy(needsAdmin = "x"), 1))
    }

    @Test fun firstRunUntilTheCardListLoadsOnce() {
        assertEquals(CardListState.FirstRun(connecting = true), SyncFooters.cards(null, connected = true, online = true))
        assertEquals(CardListState.FirstRun(connecting = false), SyncFooters.cards(null, connected = true, online = false))
        assertEquals(CardListState.Ready, SyncFooters.cards(5, connected = false, online = false))
    }

    @Test fun firstRunSaysWhenTheAddressCantBeFound() {
        val problem = "Can't find the server address"
        assertEquals(CardListState.FirstRun(connecting = true, problem = problem), SyncFooters.cards(null, true, true, problem))
        assertEquals(CardListState.FirstRun(connecting = false), SyncFooters.cards(null, true, false, problem)) // Wi-Fi off says Offline instead
        assertEquals(CardListState.Ready, SyncFooters.cards(5, true, true, problem))
    }
}
