package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.feature.people.PeopleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomPeopleDirectoryTest {
    private lateinit var db: HarbourDatabase
    private lateinit var people: RoomPeopleDirectory
    private val clock = Clock.fixed(Instant.ofEpochMilli(5_000), ZoneOffset.UTC)
    private val admin = User("c-adm", "Robin Torre", UserRole.Admin)
    private val ana = User("c-ana", "Ana Reyes", UserRole.Regular)

    @Before fun setUp() {
        db = TestDatabase.inMemory()
        db.addUser(admin); db.addUser(ana)
        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Held, holder = ana))
        people = RoomPeopleDirectory(db, clock)
    }

    @After fun tearDown() = db.close()

    @Test fun searchShowsShortNamesAndHeldCounts() = runBlocking {
        val found = people.search("ana")
        assertEquals("Ana R.", found.single().user.displayName)
        assertEquals(1, found.single().holdsItems)
        assertEquals(2, people.search("").size)
    }

    @Test fun lastActiveAdminCanNotBeDemotedOrSwitchedOff() = runBlocking {
        assertEquals(PersonChange.LastAdmin, people.set("c-adm", UserRole.Regular, true, admin))
        assertEquals(PersonChange.LastAdmin, people.set("c-adm", UserRole.Admin, false, admin))
        assertTrue(db.syncDao().unsent(10).isEmpty())

        assertEquals(PersonChange.Saved, people.set("c-ana", UserRole.Admin, true, admin))
        assertEquals(PersonChange.Saved, people.set("c-adm", UserRole.Regular, true, admin))
    }

    @Test fun changesQueuePersonSetWithOnlyWhatChanged() = runBlocking {
        people.set("c-ana", UserRole.Regular, false, admin)
        val op = db.syncDao().unsent(10).single()
        assertEquals("PERSON_SET", op.opType)
        val payload = JSONObject(op.payload)
        assertEquals("INACTIVE", payload.getString("status"))
        assertFalse(payload.has("role"))
        assertEquals("INACTIVE", db.userDao().user("c-ana")!!.status)
        // Same values again: nothing queued.
        people.set("c-ana", UserRole.Regular, false, admin)
        assertEquals(1, db.syncDao().unsent(10).size)
    }

    @Test fun controllerAsksBeforeSwitchingOffSomeoneHoldingItems() = runBlocking {
        val c = PeopleController(admin, people, CoroutineScope(Dispatchers.Unconfined), onBack = {}, searchDelayMillis = 0)
        val loaded = withTimeout(5_000) { c.state.first { !it.loading && it.people.size == 2 } }
        assertTrue(loaded.people.first { it.id == "c-adm" }.isLastAdmin)

        c.setActive("c-ana", false)
        assertNotNull(c.state.value.confirm)
        assertEquals("ACTIVE", db.userDao().user("c-ana")!!.status)

        c.confirmDeactivate()
        val done = withTimeout(5_000) { c.state.first { it.busyId == null && it.people.firstOrNull { p -> p.id == "c-ana" }?.active == false } }
        assertEquals(null, done.confirm)
    }
}
