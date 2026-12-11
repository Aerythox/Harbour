package com.vertex.harbour.core.sync

import androidx.room.withTransaction
import com.vertex.harbour.core.db.CardCacheEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.ItemEntity
import com.vertex.harbour.core.db.LabelBlockEntity
import com.vertex.harbour.core.db.LabelCodes
import com.vertex.harbour.core.db.OutboxEntity
import com.vertex.harbour.core.db.UserEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

// Room side of sync. The outbox pattern: a custody change and its op row commit together or not at all.

/**
 * Queues one op. Call ONLY inside `db.withTransaction { }` together with the change it describes,
 * so the change, the op and the seq bump are one commit. Returns the op_id.
 */
suspend fun HarbourDatabase.appendOp(
    type: String,
    payload: String,
    actorCardholderId: String?,
    at: Long,
    opId: String = UUID.randomUUID().toString(),
): String {
    check(inTransaction()) { "appendOp must run inside the transaction of the change it records" }
    val dao = syncDao()
    val seq = dao.state().nextSeq
    dao.insertOp(OutboxEntity(opId, seq, type, payload, actorCardholderId, at))
    dao.bumpSeq()
    return opId
}

/**
 * Takes the next leased INV number. Call inside the transaction that inserts the item.
 * Null: no numbers left (the phone needs to connect to lease more).
 */
suspend fun HarbourDatabase.takeLeasedLabel(): String? {
    check(inTransaction()) { "takeLeasedLabel must run inside the transaction that uses the label" }
    val dao = syncDao()
    val block = dao.openBlock(LabelCodes.PREFIX) ?: return null
    dao.takeLabel(block.prefix, block.firstValue)
    return LabelCodes.format(block.nextValue)
}

class RoomOutbox(private val db: HarbourDatabase) : Outbox {
    private val dao = db.syncDao()

    val pendingCount: Flow<Int> = dao.pendingCount()

    override suspend fun unsent(limit: Int) = dao.unsent(limit).map { it.toOp() }
    override suspend fun from(seq: Long, limit: Int) = dao.from(seq, limit).map { it.toOp() }

    override suspend fun recordResults(results: Map<String, OpResult>, at: Long) = db.withTransaction {
        results.forEach { (opId, result) -> dao.setResult(opId, result.name, at) }
    }

    override suspend fun rebase(afterSeq: Long) = db.withTransaction {
        val ids = dao.unsentIds()
        // Two steps through numbers above every one in use, so no new number ever meets an old
        // one on the unique seq index (and seq stays >= 1 throughout).
        val parked = maxOf(dao.maxSeq(), afterSeq + ids.size) + 1
        ids.forEachIndexed { i, id -> dao.setSeq(id, parked + i) }
        ids.forEachIndexed { i, id -> dao.setSeq(id, afterSeq + 1 + i) }
        dao.raiseNextSeq(afterSeq + 1 + ids.size)
    }

    private fun OutboxEntity.toOp() = SyncOp(opId, seq, opType, payload, actorCardholderId, occurredAt)
}

/** The server's card list becomes card_cache rows plus the people they belong to. */
class RoomCardCache(private val db: HarbourDatabase) : CardCacheStore {
    private val dao = db.syncDao()

    override suspend fun replaceAll(cards: List<CachedCard>, at: Long) = db.withTransaction {
        cards.distinctBy { it.cardholderId }.forEach { card ->
            val role = if (card.role == "ADMIN") "ADMIN" else "USER"
            val status = if (card.status == "ACTIVE") "ACTIVE" else "INACTIVE"
            if (dao.user(card.cardholderId) == null) {
                // No full names on the phone: the stored name is the short one.
                dao.insertUser(
                    UserEntity(
                        id = card.cardholderId, name = card.displayName, role = role, status = status, createdAt = at,
                        displayName = card.displayName, greetingName = card.greetingName, updatedAt = at,
                    ),
                )
            } else {
                dao.updatePerson(card.cardholderId, role, status, card.displayName, card.greetingName, at)
            }
        }
        dao.clearCards()
        // A number stored for two different people can't tell them apart: leave it out. One person's
        // duplicates keep the latest end date.
        val usable = cards.groupBy { it.cardHash }
            .filterValues { same -> same.map { it.cardholderId }.distinct().size == 1 }
            .map { (_, same) -> same.maxBy { it.validUntil } }
        dao.insertCards(usable.map { CardCacheEntity(it.cardHash, it.cardholderId, it.validUntil, at) })
        dao.setCardCacheAt(at)
    }
}

/**
 * Items pulled from Directus (2026-12-11): a reinstalled phone, or a second phone, gets every item
 * back. Skipped while the phone has unsent changes, so it never overwrites them; the next sync
 * pulls again once they're sent. One bad row is skipped, not fatal. No ids are logged.
 */
class RoomItemStore(private val db: HarbourDatabase) : ItemStore {
    // One transaction per item: a row a rule refuses fails its own (nested Room) transaction, which
    // would otherwise roll back the whole pull. Each checks for unsent changes again, so a change
    // made mid-pull is never overwritten.
    override suspend fun merge(items: List<RemoteItem>, at: Long): Int {
        if (db.syncDao().unsentCount() > 0) return 0
        var changed = 0
        var skipped = 0
        for (remote in items) {
            val result = try {
                db.withTransaction { mergeOne(remote, at) }
            } catch (e: android.database.SQLException) {
                Merge.Skipped // a rule refused this row; the rest still merge
            }
            when (result) {
                Merge.Changed -> changed++
                Merge.Skipped -> skipped++
                Merge.Same -> {}
                Merge.Stop -> break
            }
        }
        if (skipped > 0) android.util.Log.w("HarbourSync", "Item pull skipped $skipped item(s)")
        return changed
    }

    private enum class Merge { Changed, Same, Skipped, Stop }

    private suspend fun mergeOne(remote: RemoteItem, at: Long): Merge {
        if (db.syncDao().unsentCount() > 0) return Merge.Stop
        val dao = db.itemDao()
        val local = dao.entityById(remote.id)
        // Same code under another id: leave it for an admin rather than guess.
        if (local == null && dao.entityByCode(remote.code) != null) return Merge.Skipped
        remote.holderId?.let { ensurePerson(it, at) }
        val pulled = ItemEntity(
            id = remote.id, code = remote.code, productBarcode = remote.productBarcode, name = remote.name,
            // A removed row is UNAVAILABLE here even if the server still has its old status.
            status = if (remote.isDeleted) "UNAVAILABLE" else remote.status, holderUserId = remote.holderId,
            createdAt = local?.createdAt ?: remote.createdAt, updatedAt = remote.updatedAt,
            statusChangedAt = remote.statusChangedAt, isDeleted = remote.isDeleted,
            deletedAt = remote.deletedAt, deletedByUserId = remote.deletedById,
            deletedReason = remote.deletedReason, deletedNote = remote.deletedNote,
        )
        return when {
            local == null -> { dao.insert(pulled); Merge.Changed }
            local != pulled -> { dao.update(pulled); Merge.Changed }
            else -> Merge.Same
        }
    }

    /** A holder the card list doesn't have (e.g. card expired): a placeholder until it does. */
    private suspend fun ensurePerson(id: String, at: Long) {
        val sync = db.syncDao()
        if (sync.user(id) != null) return
        val name = com.vertex.harbour.core.model.PersonNames.FALLBACK
        sync.insertUser(UserEntity(id = id, name = name, role = "USER", status = "INACTIVE", createdAt = at,
            displayName = name, greetingName = name, updatedAt = at))
    }
}

class RoomLabelStore(private val db: HarbourDatabase) : LabelStore {
    override suspend fun remaining() = db.syncDao().labelsLeft(LabelCodes.PREFIX)

    override suspend fun add(block: LabelBlock) {
        require(block.prefix == LabelCodes.PREFIX) { "Unexpected label prefix ${block.prefix}" }
        db.syncDao().insertBlock(LabelBlockEntity(block.prefix, block.firstValue, block.lastValue, block.firstValue, System.currentTimeMillis()))
    }
}
