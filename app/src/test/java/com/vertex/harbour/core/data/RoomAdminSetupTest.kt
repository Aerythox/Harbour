package com.vertex.harbour.core.data

import androidx.test.core.app.ApplicationProvider
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.exec
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** First-run setup: the first unregistered card becomes admin, once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAdminSetupTest {

    private lateinit var db: HarbourDatabase
    private lateinit var setup: RoomAdminSetup
    private val clock = MutableClock(Instant.parse("2026-12-07T09:00:00Z"))

    @Before
    fun setUp() {
        db = TestDatabase.inMemory()
        setup = RoomAdminSetup(db, clock)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun firstCardBecomesAnActiveAdminWithItsCardAndIsLogged() = runBlocking {
        assertTrue(setup.needsFirstAdmin())

        val created = setup.createFirstAdmin(CardUid("04A1B2C3"), "  Ana Reyes ") as FirstAdminResult.Created

        assertEquals("Ana Reyes", created.admin.name)
        assertEquals(UserRole.Admin, created.admin.role)
        assertEquals(CardLookup.Registered(created.admin), RoomCardRepository(db).lookup(CardUid("04A1B2C3")))
        assertFalse(setup.needsFirstAdmin())
        val logged = db.auditDao().all().single { it.eventType == "FIRST_ADMIN_CREATED" }
        assertEquals(created.admin.id, logged.actorUserId)
    }

    @Test
    fun onlyTheFirstAdminIsCreated() = runBlocking {
        setup.createFirstAdmin(CardUid("04A1"), "Ana")

        assertEquals(FirstAdminResult.AdminAlreadyExists, setup.createFirstAdmin(CardUid("04A2"), "Ben"))
        assertEquals(1, db.auditDao().all().count { it.eventType == "FIRST_ADMIN_CREATED" })
    }

    @Test
    fun aDeactivatedAdminStillBlocksSetup() = runBlocking {
        db.addUser(User("a1", "Old Admin", UserRole.Admin), status = "INACTIVE")

        assertFalse(setup.needsFirstAdmin())
        assertEquals(FirstAdminResult.AdminAlreadyExists, setup.createFirstAdmin(CardUid("04A1"), "Ana"))
    }

    @Test
    fun aRegisteredCardCannotBecomeAdminAndBlankNamesAreRefused() = runBlocking {
        db.addUser(User("u1", "Ana", UserRole.Regular))
        db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c1', 'u1', '04A1', 'ACTIVE', 0)")

        assertEquals(FirstAdminResult.CardAlreadyRegistered, setup.createFirstAdmin(CardUid("04A1"), "Ana"))
        assertEquals(FirstAdminResult.InvalidName, setup.createFirstAdmin(CardUid("04A2"), "   "))
        assertTrue(setup.needsFirstAdmin())
    }

    @Test
    fun debugSeedHasNoAdminSoSetupRunsOnAFreshDebugInstall() = runBlocking {
        val seeded = HarbourDatabase.inMemory(ApplicationProvider.getApplicationContext(), seedDebugData = true)
        try {
            assertTrue(RoomAdminSetup(seeded, clock).needsFirstAdmin())
            assertTrue(RoomCardRepository(seeded).lookup(CardUid("DEBUG0001")) is CardLookup.Registered)
            assertEquals(CardLookup.Unknown, RoomCardRepository(seeded).lookup(CardUid("DEBUG0002")))
            assertEquals("Test Holder", seeded.itemDao().findByCode("INV-000003")!!.holderName)
        } finally {
            seeded.close()
        }
    }
}
