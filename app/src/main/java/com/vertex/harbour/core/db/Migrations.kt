package com.vertex.harbour.core.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.vertex.harbour.core.model.PersonNames

/** Schema migrations (owner: Moe). Never destructive: harbour.db is the only copy of custody records. */
object Migrations {

    /** v2: offline-first. Adds short names to users and the card cache, outbox, sync state and label blocks. */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `users` ADD COLUMN `display_name` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `users` ADD COLUMN `greeting_name` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `users` ADD COLUMN `updated_at` INTEGER NOT NULL DEFAULT 0")
            fillShortNames(db)

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `card_cache` (`card_hash` TEXT NOT NULL, `user_id` TEXT NOT NULL, " +
                    "`valid_until` INTEGER NOT NULL, `cached_at` INTEGER NOT NULL, PRIMARY KEY(`card_hash`), " +
                    "FOREIGN KEY(`user_id`) REFERENCES `users`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_card_cache_user_id` ON `card_cache` (`user_id`)")

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (`op_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
                    "`op_type` TEXT NOT NULL, `payload` TEXT NOT NULL, `actor_cardholder_id` TEXT, " +
                    "`occurred_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL DEFAULT 0, `last_error` TEXT, " +
                    "`sent_at` INTEGER, `result` TEXT, `result_at` INTEGER, PRIMARY KEY(`op_id`))",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_outbox_seq` ON `outbox` (`seq`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_result` ON `outbox` (`result`)")

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sync_state` (`id` INTEGER NOT NULL, `device_id` TEXT NOT NULL, " +
                    "`card_cache_at` INTEGER, `last_sync_at` INTEGER, `next_seq` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                    "FOREIGN KEY(`device_id`) REFERENCES `devices`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_state_device_id` ON `sync_state` (`device_id`)")

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `label_blocks` (`prefix` TEXT NOT NULL, `first_value` INTEGER NOT NULL, " +
                    "`last_value` INTEGER NOT NULL, `next_value` INTEGER NOT NULL, `leased_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`prefix`, `first_value`))",
            )

            // The phone's existing device row (made at install) becomes the sync identity.
            val devices = db.query("SELECT COUNT(*) FROM devices").use { it.moveToFirst(); it.getInt(0) }
            check(devices > 0) { "harbour: no devices row to start sync_state from" }
            db.execSQL(
                "INSERT INTO sync_state (id, device_id, card_cache_at, last_sync_at, next_seq) " +
                    "SELECT 1, id, NULL, NULL, 1 FROM devices ORDER BY rowid LIMIT 1",
            )
            SchemaRules.installV2(db)
        }
    }

    /** v3: soft delete for items (Moe 2026-12-10). Existing items stay kept (is_deleted = 0). */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `items` ADD COLUMN `is_deleted` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `items` ADD COLUMN `deleted_at` INTEGER")
            db.execSQL("ALTER TABLE `items` ADD COLUMN `deleted_by_user_id` TEXT")
            db.execSQL("ALTER TABLE `items` ADD COLUMN `deleted_reason` TEXT")
            db.execSQL("ALTER TABLE `items` ADD COLUMN `deleted_note` TEXT")
            SchemaRules.install(db)
        }
    }

    /** QR tag codes (user, 2026-12-11): the INV-only code trigger is replaced, codes unique ignoring case. */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TRIGGER IF EXISTS trg_items_code_ins")
            db.execSQL("DROP TRIGGER IF EXISTS trg_items_code_upd")
            SchemaRules.install(db)
        }
    }

    /**
     * v5 (2026-12-11): backfill runs once per database, and ops REJECTED only because a reinstall
     * restarted the seq (the server took them for old ones) are queued again. Resending a truly
     * rejected op is harmless: the server's ledger answers with the stored result.
     */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `sync_state` ADD COLUMN `backfill_done` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE `outbox` SET `result` = NULL, `result_at` = NULL WHERE `result` = 'REJECTED'")
            db.execSQL("DROP TRIGGER IF EXISTS trg_outbox_fixed")
            SchemaRules.install(db)
        }
    }

    /**
     * v6 (2026-12-11): a removed item's status is UNAVAILABLE, and only a removed item's is. Its
     * status before removal stays in the ITEM_REMOVED op and audit row (prev_status).
     */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            listOf("trg_items_status_ins", "trg_items_status_upd", "trg_items_removed_ins", "trg_items_removed_upd")
                .forEach { db.execSQL("DROP TRIGGER IF EXISTS $it") }
            db.execSQL(
                "UPDATE `items` SET `status` = 'UNAVAILABLE', `status_changed_at` = COALESCE(`deleted_at`, `status_changed_at`) " +
                    "WHERE `is_deleted` = 1",
            )
            SchemaRules.install(db)
        }
    }

    val ALL = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)

    /** Fills empty display/greeting names from the stored full name (local and debug users). */
    fun fillShortNames(db: SupportSQLiteDatabase) {
        val rows = buildList {
            db.query("SELECT id, name FROM users WHERE display_name = '' OR greeting_name = ''").use { c ->
                while (c.moveToNext()) add(c.getString(0) to c.getString(1))
            }
        }
        rows.forEach { (id, name) ->
            db.execSQL(
                "UPDATE users SET display_name = ?, greeting_name = ? WHERE id = ?",
                arrayOf(PersonNames.displayName(name), PersonNames.greetingName(name), id),
            )
        }
    }
}
