package com.vertex.harbour.core.db

import androidx.sqlite.db.SupportSQLiteDatabase
import com.vertex.harbour.core.data.InMemoryItemRepository

/**
 * Debug builds only: test users, cards and items, seeded once when the database file is created.
 *
 * No admin is seeded, so first-admin setup ([com.vertex.harbour.core.data.AdminSetup]) runs on a
 * fresh install exactly as in release: the first unregistered card tapped (a real card, or the
 * DEBUG0002 debug button) is offered the admin role. DEBUG0001 is a ready-made regular user.
 */
internal object DebugSeed {

    private data class SeedUser(val id: String, val name: String, val role: String)

    private val users = listOf(
        SeedUser("debug-user", "Test User", "USER"),
        // Holds some seed items, to test "held by someone else". Has no card.
        SeedUser("debug-holder", "Test Holder", "USER"),
    )

    /** NFC UID (uppercase hex) to user id. */
    private val cards = mapOf(
        "DEBUG0001" to "debug-user",
    )

    /** The in-memory seed's holders, as seeded here (its Test Admin becomes Test Holder). */
    private val holderIds = mapOf("debug-admin" to "debug-holder")

    /** Item id to the store barcode printed on its box (reference only). */
    private val productBarcodes = mapOf("i7" to "4800016644801")

    fun install(db: SupportSQLiteDatabase, now: Long) {
        users.forEach {
            db.execSQL(
                "INSERT INTO users (id, name, role, status, created_at) VALUES (?, ?, ?, 'ACTIVE', ?)",
                arrayOf(it.id, it.name, it.role, now),
            )
        }
        cards.forEach { (uid, userId) ->
            db.execSQL(
                "INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES (?, ?, ?, 'ACTIVE', ?)",
                arrayOf("card-$uid", userId, uid, now),
            )
        }
        InMemoryItemRepository.DEBUG_ITEMS.forEach { item ->
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, " +
                    "created_at, updated_at, status_changed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf(
                    item.id, item.code, productBarcodes[item.id], item.name, item.status.dbValue,
                    item.holder?.id?.let { holderIds[it] ?: it }, now, now, now,
                ),
            )
        }
        // The seed uses INV-000001..INV-000007, so new labels start after the highest one.
        val highest = InMemoryItemRepository.DEBUG_ITEMS.mapNotNull { LabelCodes.numberOf(it.code) }.maxOrNull() ?: 0
        db.execSQL("UPDATE label_counter SET last_value = ? WHERE prefix = 'INV'", arrayOf(highest))
    }
}
