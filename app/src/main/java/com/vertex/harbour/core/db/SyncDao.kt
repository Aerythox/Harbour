package com.vertex.harbour.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** v2 offline-first tables: outbox, sync_state, card_cache, label_blocks. */
@Dao
interface SyncDao {
    // ---- outbox ----
    @Insert
    suspend fun insertOp(op: OutboxEntity)

    @Query("SELECT * FROM outbox WHERE result IS NULL ORDER BY seq LIMIT :limit")
    suspend fun unsent(limit: Int): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE seq >= :seq ORDER BY seq LIMIT :limit")
    suspend fun from(seq: Long, limit: Int): List<OutboxEntity>

    /** Payloads of every queued op of [type] (sent or not), for the pre-sync backfill. */
    @Query("SELECT payload FROM outbox WHERE op_type = :type")
    suspend fun payloadsOf(type: String): List<String>

    /** The last INV number this phone issued from its own counter (before leased labels). */
    @Query("SELECT COALESCE(MAX(last_value), 0) FROM label_counter WHERE prefix = 'INV'")
    suspend fun localLabelHigh(): Long

    @Query("SELECT COUNT(*) FROM outbox WHERE result IS NULL")
    fun pendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE result IS NULL")
    suspend fun unsentCount(): Int

    @Query("SELECT COALESCE(MAX(seq), 0) FROM outbox")
    suspend fun maxSeq(): Long

    @Query("SELECT op_id FROM outbox WHERE result IS NULL ORDER BY seq")
    suspend fun unsentIds(): List<String>

    @Query("UPDATE outbox SET seq = :seq WHERE op_id = :opId")
    suspend fun setSeq(opId: String, seq: Long)

    @Query("UPDATE sync_state SET next_seq = :next WHERE id = 1 AND next_seq < :next")
    suspend fun raiseNextSeq(next: Long)

    @Query("UPDATE sync_state SET backfill_done = 1 WHERE id = 1")
    suspend fun setBackfillDone()

    @Query("UPDATE outbox SET result = :result, result_at = :at WHERE op_id = :opId AND result IS NULL")
    suspend fun setResult(opId: String, result: String, at: Long)

    @Query("UPDATE outbox SET attempts = attempts + 1, sent_at = :at, last_error = :error WHERE op_id IN (:opIds)")
    suspend fun markAttempt(opIds: List<String>, at: Long, error: String?)

    // ---- sync_state ----
    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun state(): SyncStateEntity

    @Query("SELECT * FROM sync_state WHERE id = 1")
    fun stateFlow(): Flow<SyncStateEntity>

    @Query("UPDATE sync_state SET next_seq = next_seq + 1 WHERE id = 1")
    suspend fun bumpSeq()

    @Query("UPDATE sync_state SET last_sync_at = :at WHERE id = 1")
    suspend fun setLastSync(at: Long)

    @Query("UPDATE sync_state SET card_cache_at = :at WHERE id = 1")
    suspend fun setCardCacheAt(at: Long)

    // ---- card_cache ----
    @Query("DELETE FROM card_cache")
    suspend fun clearCards()

    @Insert
    suspend fun insertCards(cards: List<CardCacheEntity>)

    @Query(
        "SELECT users.* FROM card_cache JOIN users ON users.id = card_cache.user_id " +
            "WHERE card_cache.card_hash IN (:hashes) AND card_cache.valid_until >= :now LIMIT 1",
    )
    suspend fun cachedUser(hashes: List<String>, now: Long): UserEntity?

    /** Every cached card matching [hashes], whatever its end date: the caller checks there is one person. */
    @Query("SELECT user_id, valid_until FROM card_cache WHERE card_hash IN (:hashes)")
    suspend fun cardMatches(hashes: List<String>): List<CardMatch>

    /** The cached card's person whatever its end date (to tell an expired card from an unknown one). */
    @Query(
        "SELECT users.* FROM card_cache JOIN users ON users.id = card_cache.user_id " +
            "WHERE card_cache.card_hash IN (:hashes) LIMIT 1",
    )
    suspend fun cachedUserAnyDate(hashes: List<String>): UserEntity?

    @Query("SELECT COUNT(*) FROM card_cache WHERE card_hash IN (:hashes)")
    suspend fun cachedCardCount(hashes: List<String>): Int

    // ---- users mirrored from the cache ----
    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun user(id: String): UserEntity?

    @Insert
    suspend fun insertUser(user: UserEntity)

    @Query(
        "UPDATE users SET role = :role, status = :status, display_name = :displayName, " +
            "greeting_name = :greetingName, updated_at = :at WHERE id = :id",
    )
    suspend fun updatePerson(id: String, role: String, status: String, displayName: String, greetingName: String, at: Long)

    // ---- label_blocks ----
    @Insert
    suspend fun insertBlock(block: LabelBlockEntity)

    @Query("SELECT COALESCE(SUM(last_value - next_value + 1), 0) FROM label_blocks WHERE prefix = :prefix")
    suspend fun labelsLeft(prefix: String): Long

    /** The oldest block that still has numbers. */
    @Query("SELECT * FROM label_blocks WHERE prefix = :prefix AND next_value <= last_value ORDER BY first_value LIMIT 1")
    suspend fun openBlock(prefix: String): LabelBlockEntity?

    @Query("UPDATE label_blocks SET next_value = next_value + 1 WHERE prefix = :prefix AND first_value = :firstValue")
    suspend fun takeLabel(prefix: String, firstValue: Long)
}

/** One cached card that matched a tap. */
data class CardMatch(
    @androidx.room.ColumnInfo(name = "user_id") val userId: String,
    @androidx.room.ColumnInfo(name = "valid_until") val validUntil: Long,
)
