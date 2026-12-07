package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.data.AdminSetup
import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.FirstAdminResult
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CardSignInTest {

    private val testUser = User("user-1", "Test User", UserRole.Regular)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val cards = FakeCards()
    private val setup = FakeAdminSetup(cards)
    private val signIn = CardSignIn(cards, setup, scope)
    private val events = Channel<IdleEvent>(Channel.UNLIMITED)

    init {
        scope.launch { signIn.events.collect { events.trySend(it) } }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun registeredCardSignsInEvenWithoutAnAdmin() {
        signIn.onCardTapped(MY_CARD)

        assertEquals(IdleEvent.SignedIn(testUser), events.tryReceive().getOrNull())
        assertNull(signIn.state.value.setup)
    }

    @Test
    fun unknownCardWithNoAdminIsOfferedSetup() {
        signIn.onCardTapped(NEW_CARD)

        assertEquals(FirstAdminSetup(NEW_CARD), signIn.state.value.setup)
        assertTrue(signIn.state.value.needsFirstAdmin)
        assertNull(events.tryReceive().getOrNull())
    }

    @Test
    fun unknownCardOnceAnAdminExistsIsNotRegistered() {
        setup.adminExists = true
        signIn.onCardTapped(NEW_CARD)

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, NEW_CARD), events.tryReceive().getOrNull())
        assertNull(signIn.state.value.setup)
    }

    @Test
    fun aFailedAdminCheckNeverOffersSetup() {
        setup.failCheck = true
        signIn.onCardTapped(NEW_CARD)

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, NEW_CARD), events.tryReceive().getOrNull())
    }

    @Test
    fun fullSetupSignsInTheNewAdminWithAWelcome() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")
        signIn.finishSetup()

        val event = events.tryReceive().getOrNull() as IdleEvent.SignedIn
        assertTrue(event.firstAdmin)
        assertEquals("Sam", event.user.name)
        assertEquals(UserRole.Admin, event.user.role)
        assertEquals(listOf(NEW_CARD to "Sam"), setup.created)
        assertEquals(SignInState(needsFirstAdmin = false), signIn.state.value)
    }

    @Test
    fun blankNameIsCaughtBeforeSaving() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("  ")
        signIn.finishSetup()

        assertEquals("Type your name.", signIn.state.value.setup!!.error)
        assertTrue(setup.created.isEmpty())
    }

    @Test
    fun saveFailureKeepsTheNameOnStepTwo() {
        setup.failCreate = true
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")
        signIn.finishSetup()

        val state = signIn.state.value.setup!!
        assertEquals(FirstAdminStep.Name, state.step)
        assertEquals("Sam", state.name)
        assertFalse(state.busy)
        assertEquals("Couldn't finish setup. Nothing was saved. Try again.", state.error)
    }

    @Test
    fun someoneElseBecameAdminFirst() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")
        setup.adminExists = true // e.g. created between the offer and the save
        signIn.finishSetup()

        assertEquals(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, NEW_CARD), events.tryReceive().getOrNull())
        assertNull(signIn.state.value.setup)
    }

    @Test
    fun cardRegisteredMeanwhileSignsInNormally() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")
        cards.registered[NEW_CARD] = testUser
        signIn.finishSetup()

        assertEquals(IdleEvent.SignedIn(testUser), events.tryReceive().getOrNull())
        assertNull(signIn.state.value.setup)
    }

    @Test
    fun sameCardAgainIsIgnoredAndADifferentCardStartsOver() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")

        signIn.onCardTapped(NEW_CARD)
        assertEquals(FirstAdminStep.Name, signIn.state.value.setup!!.step)
        assertEquals("Sam", signIn.state.value.setup!!.name)

        signIn.onCardTapped(OTHER_NEW_CARD)
        assertEquals(FirstAdminSetup(OTHER_NEW_CARD), signIn.state.value.setup)
    }

    @Test
    fun aRegisteredCardDuringSetupLeavesSetupAndSignsIn() {
        signIn.onCardTapped(NEW_CARD)
        signIn.onCardTapped(MY_CARD)

        assertNull(signIn.state.value.setup)
        assertEquals(IdleEvent.SignedIn(testUser), events.tryReceive().getOrNull())
    }

    @Test
    fun backKeepsTheNameAndCancelSavesNothing() {
        signIn.onCardTapped(NEW_CARD)
        signIn.confirmAdmin()
        signIn.onNameChange("Sam")
        signIn.backToConfirm()

        assertEquals(FirstAdminStep.Confirm, signIn.state.value.setup!!.step)
        assertEquals("Sam", signIn.state.value.setup!!.name)

        signIn.cancelSetup()
        assertNull(signIn.state.value.setup)
        assertTrue(setup.created.isEmpty())
    }

    @Test
    fun refreshShowsTheNewInstallHintOnlyWithoutAnAdmin() {
        signIn.refresh()
        assertTrue(signIn.state.value.needsFirstAdmin)

        setup.adminExists = true
        signIn.refresh()
        assertFalse(signIn.state.value.needsFirstAdmin)
    }

    private inner class FakeCards : CardRepository {
        val registered = mutableMapOf(MY_CARD to testUser)
        override suspend fun lookup(uid: CardUid): CardLookup =
            registered[uid]?.let { CardLookup.Registered(it) } ?: CardLookup.Unknown
    }

    private class FakeAdminSetup(private val cards: FakeCards) : AdminSetup {
        var adminExists = false
        var failCheck = false
        var failCreate = false
        val created = mutableListOf<Pair<CardUid, String>>()

        override suspend fun needsFirstAdmin(): Boolean {
            if (failCheck) throw IOException("locked")
            return !adminExists
        }

        override suspend fun createFirstAdmin(uid: CardUid, name: String): FirstAdminResult {
            if (failCreate) throw IOException("disk full")
            if (name.isBlank()) return FirstAdminResult.InvalidName
            if (adminExists) return FirstAdminResult.AdminAlreadyExists
            if (uid in cards.registered) return FirstAdminResult.CardAlreadyRegistered
            created += uid to name
            adminExists = true
            val admin = User("admin-1", name.trim(), UserRole.Admin)
            cards.registered[uid] = admin
            return FirstAdminResult.Created(admin)
        }
    }

    private companion object {
        val MY_CARD = CardUid("DEBUG0001")
        val NEW_CARD = CardUid("DEBUG0002")
        val OTHER_NEW_CARD = CardUid("DEBUG9999")
    }
}
