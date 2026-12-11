package com.vertex.harbour.core.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), HarbourDatabase::class.java)

    private val dbName = "migration-test"

    @Test fun v1DataSurvivesAndGetsShortNamesAndSyncState() {
        helper.createDatabase(dbName, 1).use { db ->
            SchemaRules.statements.filter { "outbox" !in it && "sync_state" !in it && "label_blocks" !in it }
                .forEach(db::execSQL)
            db.execSQL("INSERT INTO devices (id, name, last_seen_at) VALUES ('dev-1', 'Supply room phone', 0)")
            db.execSQL("INSERT INTO label_counter (prefix, last_value) VALUES ('INV', 7)")
            db.execSQL("INSERT INTO users (id, name, role, status, created_at) VALUES ('u1', 'robin de la torre', 'ADMIN', 'ACTIVE', 0)")
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at) " +
                    "VALUES ('i1', 'INV-000007', NULL, 'Label printer', 'HELD', 'u1', 0, 0, 0)",
            )
        }

        // Room validates the migrated schema against 2.json here.
        val db = helper.runMigrationsAndValidate(dbName, 2, true, Migrations.MIGRATION_1_2)

        db.query("SELECT display_name, greeting_name FROM users WHERE id = 'u1'").use {
            it.moveToFirst()
            assertEquals("Robin T.", it.getString(0))
            assertEquals("Robin", it.getString(1))
        }
        db.query("SELECT device_id, next_seq FROM sync_state WHERE id = 1").use {
            it.moveToFirst()
            assertEquals("dev-1", it.getString(0))
            assertEquals(1L, it.getLong(1))
        }
        db.query("SELECT status, holder_user_id FROM items WHERE id = 'i1'").use {
            it.moveToFirst()
            assertEquals("HELD", it.getString(0))
            assertEquals("u1", it.getString(1))
        }
        db.query("SELECT last_value FROM label_counter").use { it.moveToFirst(); assertEquals(7L, it.getLong(0)) }

        // The v2 rules are installed by the migration.
        db.execSQL("INSERT INTO outbox (op_id, seq, op_type, payload, actor_cardholder_id, occurred_at) VALUES ('a', 1, 'X', '{}', 'u1', 0)")
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("DELETE FROM outbox") }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE outbox SET payload = '{\"x\":1}'") }
        db.execSQL("UPDATE outbox SET result = 'APPLIED', result_at = 1")
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE outbox SET result = 'CONFLICT'") }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE sync_state SET next_seq = 0") }

        db.execSQL("INSERT INTO label_blocks (prefix, first_value, last_value, next_value, leased_at) VALUES ('INV', 101, 200, 101, 0)")
        db.execSQL("UPDATE label_blocks SET next_value = 150")
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE label_blocks SET next_value = 120") }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE label_blocks SET next_value = 202") }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("DELETE FROM label_blocks") }
        // Overlapping blocks are refused; the next block up is fine.
        assertThrows(SQLiteConstraintException::class.java) {
            db.execSQL("INSERT INTO label_blocks (prefix, first_value, last_value, next_value, leased_at) VALUES ('INV', 200, 299, 200, 0)")
        }
        db.execSQL("INSERT INTO label_blocks (prefix, first_value, last_value, next_value, leased_at) VALUES ('INV', 201, 300, 201, 0)")

        // seq must be exactly next_seq: no gaps, no reuse.
        assertThrows(SQLiteConstraintException::class.java) {
            db.execSQL("INSERT INTO outbox (op_id, seq, op_type, payload, actor_cardholder_id, occurred_at) VALUES ('b', 3, 'X', '{}', NULL, 0)")
        }
        db.execSQL("UPDATE sync_state SET next_seq = 2")
        db.execSQL("INSERT INTO outbox (op_id, seq, op_type, payload, actor_cardholder_id, occurred_at) VALUES ('b', 2, 'X', '{}', NULL, 0)")
        db.close()
    }

    @Test fun migrationRefusesADatabaseWithNoDevice() {
        helper.createDatabase(dbName, 1).close()
        val error = assertThrows(IllegalStateException::class.java) {
            helper.runMigrationsAndValidate(dbName, 2, true, Migrations.MIGRATION_1_2)
        }
        assertTrue(error.message!!.contains("no devices row"))
    }

    @Test fun v2ItemsSurviveAsKeptAndGetTheRemovalRules() {
        helper.createDatabase(dbName, 2).use { db ->
            SchemaRules.statements.forEach(db::execSQL)
            db.execSQL("INSERT INTO users (id, name, role, status, created_at) VALUES ('u1', 'Robin Torre', 'ADMIN', 'ACTIVE', 0)")
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at) " +
                    "VALUES ('i1', 'INV-000001', NULL, 'Drill', 'AVAILABLE', NULL, 0, 0, 0)",
            )
        }

        // Room validates the migrated schema against 3.json here.
        val db = helper.runMigrationsAndValidate(dbName, 3, true, Migrations.MIGRATION_2_3)
        db.query("SELECT is_deleted, deleted_at FROM items WHERE id = 'i1'").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
            assertTrue(it.isNull(1))
        }
        // v3 rules are installed: a removal needs its details.
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL("UPDATE items SET is_deleted = 1 WHERE id = 'i1'") }
        db.execSQL("UPDATE items SET is_deleted = 1, status = 'UNAVAILABLE', deleted_at = 5, deleted_by_user_id = 'u1', deleted_reason = 'LOST' WHERE id = 'i1'")
        db.close()
    }

    @Test fun v3PhonesLoseTheInvOnlyRuleAndGetCaseInsensitiveCodes() {
        helper.createDatabase(dbName, 3).use { db ->
            // The v3 rule as phones have it: INV labels only.
            for (event in listOf("ins" to "INSERT", "upd" to "UPDATE")) {
                db.execSQL(
                    "CREATE TRIGGER trg_items_code_${event.first} BEFORE ${event.second} ON items " +
                        "WHEN NEW.code NOT GLOB 'INV-[0-9][0-9][0-9][0-9][0-9][0-9]' " +
                        "BEGIN SELECT RAISE(ABORT, 'harbour: items.code must be an INV-000000 label'); END",
                )
            }
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at, is_deleted) " +
                    "VALUES ('i1', 'INV-000001', NULL, 'Drill', 'AVAILABLE', NULL, 0, 0, 0, 0)",
            )
        }

        val db = helper.runMigrationsAndValidate(dbName, 4, true, Migrations.MIGRATION_3_4)
        val insert = "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at, is_deleted) " +
            "VALUES (?, ?, NULL, 'Projector', 'AVAILABLE', NULL, 0, 0, 0, 0)"
        db.execSQL(insert, arrayOf("i2", "Asset-7781"))
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL(insert, arrayOf("i3", "ASSET-7781")) }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL(insert, arrayOf("i4", "inv-5")) }
        assertThrows(SQLiteConstraintException::class.java) { db.execSQL(insert, arrayOf("i5", "two\nlines")) }
        db.close()
    }

    @Test fun v4PhonesGetBackfillDoneAndRestartRejectedOpsAreQueuedAgain() {
        helper.createDatabase(dbName, 4).use { db ->
            db.execSQL("INSERT INTO outbox (op_id, seq, op_type, payload, actor_cardholder_id, occurred_at, result, result_at) VALUES ('a', 1, 'X', '{}', NULL, 0, 'REJECTED', 5)")
            db.execSQL("INSERT INTO outbox (op_id, seq, op_type, payload, actor_cardholder_id, occurred_at, result, result_at) VALUES ('b', 2, 'X', '{}', NULL, 0, 'APPLIED', 5)")
        }
        val db = helper.runMigrationsAndValidate(dbName, 5, true, Migrations.MIGRATION_4_5)
        db.query("SELECT op_id FROM outbox WHERE result IS NULL").use {
            it.moveToFirst()
            assertEquals("a", it.getString(0))
            assertEquals(1, it.count)
        }
        db.close()
    }

    @Test fun v5RemovedItemsBecomeUnavailableAndOnlyThoseMayBe() {
        helper.createDatabase(dbName, 5).use { db ->
            db.execSQL("INSERT INTO users (id, name, role, status, created_at) VALUES ('u1', 'Robin Torre', 'ADMIN', 'ACTIVE', 0)")
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at, " +
                    "is_deleted, deleted_at, deleted_by_user_id, deleted_reason) " +
                    "VALUES ('i1', 'INV-000001', NULL, 'Saw', 'MISSING', NULL, 0, 9, 1, 1, 9, 'u1', 'LOST')",
            )
            db.execSQL(
                "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, status_changed_at) " +
                    "VALUES ('i2', 'INV-000002', NULL, 'Drill', 'AVAILABLE', NULL, 0, 0, 0)",
            )
        }
        val db = helper.runMigrationsAndValidate(dbName, 6, true, Migrations.MIGRATION_5_6)
        db.query("SELECT id, status, status_changed_at FROM items ORDER BY id").use {
            it.moveToFirst(); assertEquals(listOf("i1", "UNAVAILABLE", "9"), listOf(it.getString(0), it.getString(1), it.getString(2)))
            it.moveToNext(); assertEquals("AVAILABLE", it.getString(1))
        }
        assertThrows(SQLiteConstraintException::class.java) {
            db.execSQL("UPDATE items SET status = 'UNAVAILABLE' WHERE id = 'i2'")
        }
        assertThrows(SQLiteConstraintException::class.java) {
            db.execSQL("UPDATE items SET status = 'AVAILABLE' WHERE id = 'i1'")
        }
        db.close()
    }
}
