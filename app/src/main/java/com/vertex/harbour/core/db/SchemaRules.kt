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
 */
object SchemaRules {

    const val LATE_CONFIRM_WINDOW_MILLIS = 30L * 60L * 1000L

    private const val INV_GLOB = "INV-[0-9][0-9][0-9][0-9][0-9][0-9]"

    private fun inList(vararg values: String) = values.joinToString(",", "(", ")") { "'$it'" }

    private val USER_ROLES = inList("USER", "ADMIN")
    private val USER_STATUSES = inList("ACTIVE", "INACTIVE")
    private val CARD_STATUSES = inList("ACTIVE", "LOST", "REVOKED")
    private val ITEM_STATUSES = inList("AVAILABLE", "HELD", "UNVERIFIED", "MISSING")
    private val SESSION_STATUSES = inList("OPEN", "CONFIRMED", "EXPIRED", "CANCELLED")
    private val RESOLUTIONS = inList("CONFIRMED", "RESTORED", "MISSING")
    private val ACTIONS = inList("TAKE", "RETURN")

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
        addAll(onWrite("items", "status", "NEW.status NOT IN $ITEM_STATUSES",
            "items.status has an invalid value"))
        addAll(onWrite("items", "holder",
            "(NEW.status IN ('HELD','UNVERIFIED')) <> (NEW.holder_user_id IS NOT NULL)",
            "items.holder_user_id must be set exactly when status is HELD or UNVERIFIED"))
        // Every item carries a Harbour label; GLOB is case-sensitive, like the codes.
        addAll(onWrite("items", "code", "NEW.code NOT GLOB '$INV_GLOB'",
            "items.code must be an INV-000000 label"))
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
    }

    fun install(db: SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
    }
}
