package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class CardSignInTest {

    private val testUser = User("user-1", "Test User", UserRole.Regular)
    private val testAdmin = User("admin-1", "Test Admin", UserRole.Admin)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val cards = FakeCards()
    private var refreshes = 0
    private var addOnRefresh: CardUid? = null
    private val signIn = CardSignIn(cards, scope) {
        refreshes++
        addOnRefresh?.let { cards.extra[it] = testUser }
        addOnRefresh != null
    }
    private val events = Channel<IdleEvent>(Channel.UNLIMITED)

    init {
        scope.launch { signIn.events.collect { events.trySend(it) } }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun registeredCardsSignIn() {
        signIn.onCardTapped(MY_CARD)
        signIn.onCardTapped(ADMIN_CARD)

        assertEquals(IdleEvent.SignedIn(testUser), events.tryReceive().getOrNull())
        assertEquals(IdleEvent.SignedIn(testAdmin), events.tryReceive().getOrNull())
    }

    @Test
    fun unknownCardIsNotRegisteredAndNeverOfferedAdmin() {
        signIn.onCardTapped(NEW_CARD)

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, NEW_CARD), events.tryReceive().getOrNull())
        assertEquals(null, events.tryReceive().getOrNull())
    }

    @Test
    fun aCardAddedSinceTheLastDownloadSignsInAfterOneRefresh() {
        addOnRefresh = NEW_CARD
        signIn.onCardTapped(NEW_CARD)

        assertEquals(IdleEvent.SignedIn(testUser), events.tryReceive().getOrNull())
        assertEquals(1, refreshes)
    }

    @Test
    fun anUnknownCardIsRefreshedOnlyOnceBeforeRejecting() {
        signIn.onCardTapped(NEW_CARD)

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, NEW_CARD), events.tryReceive().getOrNull())
        assertEquals(1, refreshes)
    }

    @Test
    fun inactiveAndPausedCardsAreRejectedWithTheirReason() {
        signIn.onCardTapped(OFF_CARD)
        signIn.onCardTapped(PAUSED_CARD)

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.Inactive, OFF_CARD), events.tryReceive().getOrNull())
        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.Paused, PAUSED_CARD), events.tryReceive().getOrNull())
    }

    private inner class FakeCards : CardRepository {
        val extra = mutableMapOf<CardUid, User>()
        override suspend fun lookup(uid: CardUid): CardLookup = extra[uid]?.let { CardLookup.Registered(it) } ?: when (uid) {
            MY_CARD -> CardLookup.Registered(testUser)
            ADMIN_CARD -> CardLookup.Registered(testAdmin)
            OFF_CARD -> CardLookup.Inactive(testUser)
            PAUSED_CARD -> CardLookup.Paused(testUser)
            else -> CardLookup.Unknown
        }
    }

    private companion object {
        val MY_CARD = CardUid("DEBUG0001")
        val ADMIN_CARD = CardUid("DEBUG0002")
        val NEW_CARD = CardUid("DEBUG9999")
        val OFF_CARD = CardUid("DEBUG0003")
        val PAUSED_CARD = CardUid("DEBUG0004")
    }
}
