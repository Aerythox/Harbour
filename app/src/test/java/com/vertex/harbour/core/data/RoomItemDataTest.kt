package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.exec
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.db.mapOfJson
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Item and card lookups, and Register items, against the database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomItemDataTest {

    private lateinit var db: HarbourDatabase
    private val clock = MutableClock(Instant.parse("2026-12-07T09:00:00Z"))
    private val ana = User("u1", "Ana", UserRole.Regular)
    private val admin = User("a1", "Admin", UserRole.Admin)

    @Before
    fun setUp() {
        db = TestDatabase.inMemory()
        db.addUser(ana)
        db.addUser(admin)
    }

    @After
    fun tearDown() = db.close()

    // Lookups

    @Test
    fun lookupTellsItemsStoreBarcodesAndUnknownCodesApart() = runBlocking {
        db.putItem(Item("i1", "INV-000001", "Scissors", ItemStatus.Held, holder = ana), productBarcode = "4800016644801")
        val repo = RoomItemRepository(db)

        val found = repo.lookup("INV-000001") as ItemLookup.Found
        assertEquals("Ana", found.item.holder?.name)
        assertEquals(ItemLookup.StoreBarcode(1), repo.lookup("4800016644801"))
        // Codes match ignoring case, like Directus's unique check (QR codes, 2026-12-11).
        assertEquals("i1", (repo.lookup("inv-000001") as ItemLookup.Found).item.id)
        assertEquals(ItemLookup.Unknown, repo.lookup("INV-000002"))
        assertEquals(null, repo.findByCode("4800016644801"))
    }

    @Test
    fun cardLookupChecksCardAndUserStatus() = runBlocking {
        db.addUser(User("u2", "Ben", UserRole.Regular), status = "INACTIVE")
        db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c1', 'u1', '04A1', 'ACTIVE', 0)")
        db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c2', 'u1', '04A2', 'LOST', 0)")
        db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c3', 'u2', '04A3', 'ACTIVE', 0)")
        val cards = RoomCardRepository(db)

        assertEquals(CardLookup.Registered(ana), cards.lookup(CardUid("04A1")))
        assertEquals(CardLookup.Inactive(ana), cards.lookup(CardUid("04A2")))
        assertTrue(cards.lookup(CardUid("04A3")) is CardLookup.Inactive)
        assertEquals(CardLookup.Unknown, cards.lookup(CardUid("FFFF")))
    }

    // Register items

    @Test
    fun registerAssignsConsecutiveInvLabelsAndLogs() = runBlocking {
        val registry = RoomItemRegistry(db, clock)

        val first = registry.register("  Stapler ", productBarcode = null, admin = admin) as RegisterResult.Registered
        val second = registry.register("Scissors", productBarcode = "4800016644801", admin = admin) as RegisterResult.Registered

        assertEquals("INV-000001", first.item.code)
        assertEquals("Stapler", first.item.name)
        assertEquals(ItemStatus.Available, first.item.status)
        assertEquals("INV-000002", second.item.code)
        val logged = db.auditDao().all().filter { it.eventType == "ITEM_REGISTERED" }
        assertEquals(2, logged.size)
        assertEquals("a1", logged[1].actorUserId)
        assertEquals("4800016644801", mapOfJson(logged[1].details)["productBarcode"])
    }

    @Test
    fun productInfoCountsUnitsAndSuggestsAName() = runBlocking {
        val registry = RoomItemRegistry(db, clock)
        registry.register("Scissors", "4800016644801", admin)
        clock.now = clock.now.plusSeconds(60)
        registry.register("Scissors (blue)", "4800016644801", admin)

        val info = registry.productInfo("4800016644801")
        assertEquals(2, info.units.size)
        assertEquals("Scissors (blue)", info.suggestedName)
        assertEquals(0, registry.productInfo("123").units.size)
    }

    @Test
    fun registerRejectsBadInputAndSavesNothing() = runBlocking {
        val registry = RoomItemRegistry(db, clock)

        assertEquals(RegisterResult.InvalidName, registry.register("  ", null, admin))
        assertTrue(registry.register("Pen", "INV-000009", admin) is RegisterResult.InvalidBarcode)
        assertTrue(registry.register("Pen", " 123", admin) is RegisterResult.InvalidBarcode)
        assertEquals(0, db.itemDao().all().size)
        assertEquals(0L, db.labelDao().lastValue())
    }

    @Test
    fun registerSkipsLabelNumbersAlreadyInUse() = runBlocking {
        db.putItem(Item("old", "INV-000001", "Old label", ItemStatus.Available)) // e.g. a seeded item

        val item = (RoomItemRegistry(db, clock).register("Pen", null, admin) as RegisterResult.Registered).item

        assertEquals("INV-000002", item.code)
    }

    @Test
    fun aQrCodeIsTheItemsCodeUniqueIgnoringCase() = runBlocking {
        val registry = RoomItemRegistry(db, clock)

        val item = (registry.register("Projector", null, admin, tagCode = "Asset-7781") as RegisterResult.Registered).item
        assertEquals("Asset-7781", item.code)
        assertEquals(0L, db.labelDao().lastValue()) // no INV label used

        assertEquals(RegisterResult.TagInUse("Projector"), registry.register("Other", null, admin, tagCode = "ASSET-7781"))
        assertEquals("Projector", registry.itemWithCode("asset-7781")?.name)
        assertTrue(registry.register("Pen", null, admin, tagCode = "inv-12") is RegisterResult.InvalidTag)
        assertEquals(1, db.itemDao().all().size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun onlyAdminsRegister(): Unit = runBlocking {
        RoomItemRegistry(db, clock).register("Pen", null, ana)
    }
}
