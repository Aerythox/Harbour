package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.db.mapOfJson
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** The session contract against the on-device database, with its triggers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomSessionRepositoryTest : SessionRepositoryContract() {

    private lateinit var db: HarbourDatabase
    private lateinit var store: RoomSessionRepository
    override val repo: SessionRepository get() = store

    override fun setUp() {
        db = TestDatabase.inMemory()
        store = RoomSessionRepository(db, clock)
    }

    @After
    fun tearDown() = db.close()

    override fun seedUsers(vararg users: User) = users.forEach { db.addUser(it) }

    override fun putItem(item: Item) = db.putItem(item)

    override fun itemNow(item: Item): Item = runBlocking { db.itemDao().findById(item.id)!!.toModel() }

    override fun stored(sessionId: String): StoredView? = runBlocking {
        val s = db.sessionDao().session(sessionId) ?: return@runBlocking null
        StoredView(
            status = s.status,
            openerId = s.openerUserId,
            expiresAt = Instant.ofEpochMilli(s.expiresAt),
            closedAt = s.closedAt?.let(Instant::ofEpochMilli),
            confirmedAt = s.confirmedAt?.let(Instant::ofEpochMilli),
            lines = db.sessionDao().lines(sessionId).map { it.itemId to Instant.ofEpochMilli(it.scannedAt) },
        )
    }

    override fun audit(): List<AuditView> = runBlocking {
        db.auditDao().all().map { AuditView(it.sessionId, it.eventType, mapOfJson(it.details)) }
    }
}
