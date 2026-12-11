package com.vertex.harbour.core.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Rules the database enforces itself, as SQLite triggers (owner: Moe).
 *
 * Room cannot declare CHECK constraints or partial indexes, and a migration validates every index
 * against the entities, so every rule lives here as a trigger instead. A broken rule aborts the
 * statement with "harbour: ..." and rolls back the surrounding transaction.
 *
 * Installed when the database is created. A future migration that touches these tables must
 * re-run [install] (every statement is CREATE TRIGGER IF NOT EXISTS).
 *
 * Because of IF NOT EXISTS, changing an existing trigger's logic here never reaches phones that
 * already have it. A changed rule needs a new trigger name, or a DROP TRIGGER in its migration.
 */
object SchemaRules {

    const val LATE_CONFIRM_WINDOW_MILLIS = 30L * 60L * 1000L

    private const val INV_GLOB = "INV-[0-9][0-9][0-9][0-9][0-9][0-9]"

    private fun inList(vararg values: String) = values.joinToString(",", "(", ")") { "'$it'" }

    private val USER_ROLES = inList("USER", "ADMIN")
    private val USER_STATUSES = inList("ACTIVE", "INACTIVE")
    private val CARD_STATUSES = inList("ACTIVE", "LOST", "REVOKED")
    /** Statuses a scan can see: a removed (UNAVAILABLE) item never enters a session. */
    private val ITEM_STATUSES = inList("AVAILABLE", "HELD", "UNVERIFIED", "MISSING")
    private val ITEM_STATUSES_V6 = inList("AVAILABLE", "HELD", "UNVERIFIED", "MISSING", "UNAVAILABLE")
    private val SESSION_STATUSES = inList("OPEN", "CONFIRMED", "EXPIRED", "CANCELLED")
    private val RESOLUTIONS = inList("CONFIRMED", "RESTORED", "MISSING")
    private val ACTIONS = inList("TAKE", "RETURN")
    private val OP_RESULTS = inList("APPLIED", "CONFLICT", "REJECTED")

    /** BEFORE INSERT and BEFORE UPDATE triggers that abort when [condition] holds for NEW. */
    private fun onWrite(table: String, name: String, condition: String, message: String) = listOf(
        trigger("${table}_${name}_ins", "BEFORE INSERT ON $table", condition, message),
        trigger("${table}_${name}_upd", "BEFORE UPDATE ON $table", condition, message),
    )

    private fun trigger(name: String, event: String, condition: String?, message: String): String {
        val whenClause = if (condition == null) "" else " WHEN $condition"
        return "CREATE TRIGGER IF NOT EXISTS trg_$name $event$whenClause " +
            "BEGIN SELECT RAISE(ABORT, 'harbour: $message'); END"
    }

    val statements: List<String> = buildList {
        // users, id_cards
        addAll(onWrite("users", "values",
            "NEW.role NOT IN $USER_ROLES OR NEW.status NOT IN $USER_STATUSES",
            "users.role or users.status has an invalid value"))
        addAll(onWrite("id_cards", "values",
            "NEW.status NOT IN $CARD_STATUSES OR NEW.uid <> upper(NEW.uid) OR NEW.uid = ''",
            "id_cards.status is invalid or uid is not uppercase hex"))

        // items
        // v6 name, so phones with the old list get this one (see MIGRATION_5_6).
        addAll(onWrite("items", "status_v6", "NEW.status NOT IN $ITEM_STATUSES_V6",
            "items.status has an invalid value"))
        addAll(onWrite("items", "holder",
            "(NEW.status IN ('HELD','UNVERIFIED')) <> (NEW.holder_user_id IS NOT NULL)",
            "items.holder_user_id must be set exactly when status is HELD or UNVERIFIED"))
        // Every item carries a Harbour label; GLOB is case-sensitive, like the codes.
        // An INV label, or a QR tag code (v4, user 2026-12-11; same rules as TagCodes). The name
        // changed from items_code so phones that had the INV-only trigger get this one.
        addAll(onWrite("items", "code_v4",
            "NEW.code NOT GLOB '$INV_GLOB' AND (NEW.code = '' OR NEW.code <> trim(NEW.code) " +
                "OR length(NEW.code) > ${TagCodes.MAX_LENGTH} OR upper(substr(NEW.code, 1, 4)) = 'INV-' " +
                "OR instr(NEW.code, char(9)) > 0 OR instr(NEW.code, char(10)) > 0 OR instr(NEW.code, char(13)) > 0)",
            "items.code must be an INV-000000 label or a QR code"))
        addAll(onWrite("items", "product_barcode",
            "NEW.product_barcode IS NOT NULL AND (trim(NEW.product_barcode) = '' " +
                "OR NEW.product_barcode <> trim(NEW.product_barcode) OR NEW.product_barcode GLOB 'INV-*')",
            "items.product_barcode must be a store barcode, not empty or an INV label"))

        // sessions
        addAll(onWrite("sessions", "values",
            "NEW.status NOT IN $SESSION_STATUSES OR (NEW.resolution IS NOT NULL AND NEW.resolution NOT IN $RESOLUTIONS)",
            "sessions.status or sessions.resolution has an invalid value"))
        add(trigger("sessions_one_open", "BEFORE INSERT ON sessions",
            "NEW.status = 'OPEN' AND EXISTS " +
                "(SELECT 1 FROM sessions WHERE device_id = NEW.device_id AND status = 'OPEN')",
            "only one OPEN session per device"))
        add(trigger("sessions_insert_open", "BEFORE INSERT ON sessions", "NEW.status <> 'OPEN'",
            "a session must start OPEN"))
        add(trigger("sessions_transition", "BEFORE UPDATE OF status ON sessions",
            "NEW.status <> OLD.status AND NOT (" +
                "(OLD.status = 'OPEN' AND NEW.status IN ('CONFIRMED','EXPIRED','CANCELLED')) " +
                "OR (OLD.status = 'EXPIRED' AND NEW.status = 'CONFIRMED'))",
            "invalid session status change"))
        add(trigger("sessions_late_confirm", "BEFORE UPDATE OF status ON sessions",
            "OLD.status = 'EXPIRED' AND NEW.status = 'CONFIRMED' AND NEW.resolved_by_user_id IS NULL " +
                "AND (NEW.confirmed_at IS NULL OR NEW.confirmed_at > OLD.expires_at + $LATE_CONFIRM_WINDOW_MILLIS)",
            "late confirm is only allowed within 30 minutes of expiry; after that an admin must resolve"))

        // session_items: values, and draft lines change only while their session is OPEN
        addAll(onWrite("session_items", "values",
            "NEW.action NOT IN $ACTIONS OR NEW.status_at_scan NOT IN $ITEM_STATUSES",
            "session_items.action or status_at_scan has an invalid value"))
        addAll(onWrite("session_items", "open",
            "(SELECT status FROM sessions WHERE id = NEW.session_id) IS NOT 'OPEN'",
            "session lines can only change while the session is OPEN"))
        add(trigger("session_items_open_del", "BEFORE DELETE ON session_items",
            "(SELECT status FROM sessions WHERE id = OLD.session_id) IS NOT 'OPEN'",
            "session lines can only change while the session is OPEN"))

        // audit_log is append-only
        add(trigger("audit_log_no_update", "BEFORE UPDATE ON audit_log", null, "audit_log is append-only"))
        add(trigger("audit_log_no_delete", "BEFORE DELETE ON audit_log", null, "audit_log is append-only"))
        add(trigger("audit_log_event", "BEFORE INSERT ON audit_log", "trim(NEW.event_type) = ''",
            "audit_log.event_type is required"))

        // label_counter only counts up, and is never deleted
        addAll(onWrite("label_counter", "prefix", "NEW.prefix <> 'INV' OR NEW.last_value < 0",
            "label_counter holds only the INV prefix"))
        add(trigger("label_counter_up", "BEFORE UPDATE ON label_counter", "NEW.last_value < OLD.last_value",
            "label numbers are never reused"))
        add(trigger("label_counter_no_delete", "BEFORE DELETE ON label_counter", null,
            "label numbers are never reused"))

        // ---- v2 ----
        // outbox: rows are never deleted; what was sent never changes; a result is final
        addAll(onWrite("outbox", "values",
            "trim(NEW.op_type) = '' OR NEW.seq < 1 OR (NEW.result IS NOT NULL AND NEW.result NOT IN $OP_RESULTS)",
            "outbox.op_type, seq or result has an invalid value"))
        // v5: an unsent op may be renumbered (a reinstall restarts the numbering); a sent one never.
        add(trigger("outbox_fixed_v5", "BEFORE UPDATE ON outbox",
            "NEW.op_id <> OLD.op_id OR (NEW.seq <> OLD.seq AND OLD.result IS NOT NULL) OR NEW.op_type <> OLD.op_type OR NEW.payload <> OLD.payload " +
                "OR NEW.actor_cardholder_id IS NOT OLD.actor_cardholder_id OR NEW.occurred_at <> OLD.occurred_at",
            "an outbox op never changes once written"))
        add(trigger("outbox_result_final", "BEFORE UPDATE ON outbox",
            "OLD.result IS NOT NULL AND NEW.result IS NOT OLD.result",
            "an outbox result is final"))
        add(trigger("outbox_no_delete", "BEFORE DELETE ON outbox", null, "outbox rows are never deleted"))
        // Gap-free: each op takes exactly sync_state.next_seq (then the writer bumps it, same transaction).
        add(trigger("outbox_seq_next", "BEFORE INSERT ON outbox",
            "NEW.seq IS NOT (SELECT next_seq FROM sync_state WHERE id = 1)",
            "outbox seq must be sync_state.next_seq"))

        // sync_state: seq numbers are never reused
        addAll(onWrite("sync_state", "values", "NEW.id <> 1 OR NEW.next_seq < 1",
            "sync_state has one row and next_seq starts at 1"))
        add(trigger("sync_state_seq_up", "BEFORE UPDATE ON sync_state", "NEW.next_seq < OLD.next_seq",
            "outbox seq numbers are never reused"))

        // label_blocks: like label_counter, numbers only go up and blocks are never removed
        addAll(onWrite("label_blocks", "values",
            "NEW.prefix <> 'INV' OR NEW.first_value < 1 OR NEW.last_value < NEW.first_value " +
                "OR NEW.next_value < NEW.first_value OR NEW.next_value > NEW.last_value + 1",
            "label_blocks values are out of range"))
        add(trigger("label_blocks_up", "BEFORE UPDATE ON label_blocks",
            "NEW.next_value < OLD.next_value OR NEW.first_value <> OLD.first_value OR NEW.last_value <> OLD.last_value",
            "label numbers are never reused"))
        add(trigger("label_blocks_no_delete", "BEFORE DELETE ON label_blocks", null,
            "label numbers are never reused"))
        add(trigger("label_blocks_no_overlap", "BEFORE INSERT ON label_blocks",
            "EXISTS (SELECT 1 FROM label_blocks WHERE prefix = NEW.prefix " +
                "AND NEW.first_value <= last_value AND NEW.last_value >= first_value)",
            "label blocks must not overlap"))
    }

    /** v3 rules: they name the soft-delete columns, so only [Migrations.MIGRATION_2_3] or later may install them. */
    val v3Statements: List<String> = buildList {
        // items soft delete: removal details set exactly when removed; a removed item is UNAVAILABLE
        // (and only a removed one is, v6) and can't be put into a session.
        addAll(onWrite("items", "removed_v6",
            "NEW.is_deleted NOT IN (0, 1) " +
                "OR (NEW.is_deleted = 0 AND NEW.status = 'UNAVAILABLE') " +
                "OR (NEW.is_deleted = 1 AND (NEW.status <> 'UNAVAILABLE' OR NEW.deleted_at IS NULL " +
                "OR NEW.deleted_by_user_id IS NULL OR NEW.deleted_reason IS NULL " +
                "OR NEW.deleted_reason NOT IN ('LOST','BROKEN','RETIRED','OTHER') " +
                "OR (NEW.deleted_note IS NOT NULL AND length(NEW.deleted_note) > 200))) " +
                "OR (NEW.is_deleted = 0 AND (NEW.deleted_at IS NOT NULL OR NEW.deleted_by_user_id IS NOT NULL " +
                "OR NEW.deleted_reason IS NOT NULL OR NEW.deleted_note IS NOT NULL))",
            "removal details are invalid, or a removed item is held"))
        add(trigger("session_items_not_removed", "BEFORE INSERT ON session_items",
            "(SELECT is_deleted FROM items WHERE id = NEW.item_id) = 1",
            "a removed item cannot be scanned"))
    }

    /** Every rule for the current schema. */
    /** v4: codes are unique ignoring case, as in Directus (QR codes may be any case). */
    val v4Statements: List<String> = listOf(
        trigger("items_code_nocase_ins", "BEFORE INSERT ON items",
            "EXISTS (SELECT 1 FROM items WHERE code = NEW.code COLLATE NOCASE)",
            "items.code is already used (ignoring case)"),
        trigger("items_code_nocase_upd", "BEFORE UPDATE OF code ON items",
            "EXISTS (SELECT 1 FROM items WHERE code = NEW.code COLLATE NOCASE AND id <> NEW.id)",
            "items.code is already used (ignoring case)"),
    )

    val all: List<String> get() = statements + v3Statements + v4Statements

    fun install(db: SupportSQLiteDatabase) {
        all.forEach(db::execSQL)
    }

    /** Rules that exist at schema v2 (for [Migrations.MIGRATION_1_2], which must not depend on later columns). */
    fun installV2(db: SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
    }
}
