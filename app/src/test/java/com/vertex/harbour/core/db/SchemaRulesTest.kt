package com.vertex.harbour.core.db

import android.database.SQLException
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.exec
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each rule in [SchemaRules] rejects bad data and lets good data through. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SchemaRulesTest {

    private lateinit var db: HarbourDatabase
    private lateinit var device: String
    private val ana = User("u1", "Ana", UserRole.Regular)
    private val admin = User("a1", "Admin", UserRole.Admin)

    @Before
    fun setUp() {
        db = TestDatabase.inMemory()
        db.addUser(ana)
        db.addUser(admin)
        device = runBlocking { db.deviceDao().thisDevice()!!.id }
    }

    @After
    fun tearDown() = db.close()

    private fun rejected(rule: String, block: () -> Unit) {
        try {
            block()
            fail("Expected the database to reject: $rule")
        } catch (e: SQLException) {
            assertTrue("Wrong error for '$rule': ${e.message}", e.message.orEmpty().contains("harbour:"))
        }
    }

    private fun insertItem(code: String, status: String = "AVAILABLE", holder: String? = null, barcode: String? = null) =
        db.exec(
            "INSERT INTO items (id, code, product_barcode, name, status, holder_user_id, created_at, updated_at, " +
                "status_changed_at) VALUES (?, ?, ?, 'Thing', ?, ?, 0, 0, 0)",
            "id-$code", code, barcode, status, holder,
        )

    private fun insertSession(id: String, status: String = "OPEN", expiresAt: Long = 180_000) = db.exec(
        "INSERT INTO sessions (id, opener_user_id, device_id, status, opened_at, expires_at) VALUES (?, 'u1', ?, ?, 0, ?)",
        id, device, status, expiresAt,
    )

    @Test
    fun databaseStartsWithOneDeviceAndAnUnusedLabelCounter() = runBlocking {
        assertEquals(0L, db.labelDao().lastValue())
    }

    @Test
    fun holderIsRequiredExactlyForHeldAndUnverified() {
        rejected("AVAILABLE with a holder") { insertItem("INV-000001", "AVAILABLE", holder = "u1") }
        rejected("HELD without a holder") { insertItem("INV-000002", "HELD") }
        rejected("MISSING with a holder") { insertItem("INV-000003", "MISSING", holder = "u1") }
        insertItem("INV-000004", "HELD", holder = "u1")
        insertItem("INV-000005", "UNVERIFIED", holder = "u1")
        rejected("clearing the holder of a HELD item") {
            db.exec("UPDATE items SET holder_user_id = NULL WHERE code = 'INV-000004'")
        }
    }

    @Test
    fun itemCodesAreInvLabelsOrQrCodes() {
        rejected("lowercase label") { insertItem("inv-000001") }
        rejected("too few digits") { insertItem("INV-00001") }
        rejected("empty") { insertItem("") }
        rejected("spaces around") { insertItem(" ASSET-1") }
        rejected("too long") { insertItem("Q".repeat(65)) }
        rejected("bad status") { insertItem("INV-000001", "LOST") }
        insertItem("INV-000001")
        insertItem("4800016644801") // a QR code can hold digits only
        insertItem("Q".repeat(64))
        rejected("same code in another case") { insertItem("q".repeat(64)) }
    }

    @Test
    fun productBarcodeIsOptionalReferenceButNeverALabel() {
        insertItem("INV-000001", barcode = "4800016644801")
        insertItem("INV-000002", barcode = "4800016644801") // not unique: several units of one product
        rejected("INV label as product barcode") { insertItem("INV-000003", barcode = "INV-000001") }
        rejected("blank product barcode") { insertItem("INV-000004", barcode = " ") }
    }

    @Test
    fun auditLogIsAppendOnly() {
        db.exec("INSERT INTO audit_log (event_type, details, created_at) VALUES ('TEST', '{}', 0)")
        rejected("audit update") { db.exec("UPDATE audit_log SET event_type = 'X'") }
        rejected("audit delete") { db.exec("DELETE FROM audit_log") }
        rejected("empty event type") { db.exec("INSERT INTO audit_log (event_type, details, created_at) VALUES ('', '{}', 0)") }
    }

    @Test
    fun onlyOneOpenSessionPerDevice() {
        insertSession("s1")
        rejected("second OPEN session") { insertSession("s2") }
        rejected("session not starting OPEN") { insertSession("s3", status = "CONFIRMED") }
    }

    @Test
    fun closedSessionsCannotReopenOrChangeOutcome() {
        insertSession("s1")
        db.exec("UPDATE sessions SET status = 'CANCELLED', closed_at = 10 WHERE id = 's1'")
        rejected("reopen") { db.exec("UPDATE sessions SET status = 'OPEN' WHERE id = 's1'") }
        rejected("cancelled to confirmed") { db.exec("UPDATE sessions SET status = 'CONFIRMED' WHERE id = 's1'") }
    }

    @Test
    fun lateConfirmOnlyWithin30MinutesUnlessAnAdminResolves() {
        val window = SchemaRules.LATE_CONFIRM_WINDOW_MILLIS
        listOf("late-ok", "late-too-late", "admin").forEach {
            insertSession(it, expiresAt = 180_000)
            db.exec("UPDATE sessions SET status = 'EXPIRED', closed_at = 180000 WHERE id = ?", it)
        }

        db.exec("UPDATE sessions SET status = 'CONFIRMED', confirmed_at = ? WHERE id = 'late-ok'", 180_000 + window)
        rejected("confirm 1 ms after the window") {
            db.exec("UPDATE sessions SET status = 'CONFIRMED', confirmed_at = ? WHERE id = 'late-too-late'", 180_001 + window)
        }
        db.exec(
            "UPDATE sessions SET status = 'CONFIRMED', confirmed_at = ?, resolved_by_user_id = 'a1', " +
                "resolution = 'CONFIRMED' WHERE id = 'admin'",
            180_000 + 10 * window,
        )
    }

    @Test
    fun sessionLinesOnlyChangeWhileOpen() {
        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Available))
        insertSession("s1")
        val addLine = "INSERT INTO session_items (id, session_id, item_id, action, status_at_scan, scanned_at) " +
            "VALUES (?, 's1', 'i1', 'TAKE', 'AVAILABLE', 0)"
        db.exec(addLine, "l1")
        rejected("bad action") {
            db.exec("UPDATE session_items SET action = 'BORROW' WHERE id = 'l1'")
        }
        db.exec("UPDATE sessions SET status = 'EXPIRED', closed_at = 1 WHERE id = 's1'")
        rejected("delete line of closed session") { db.exec("DELETE FROM session_items WHERE id = 'l1'") }
        rejected("edit line of closed session") { db.exec("UPDATE session_items SET scanned_at = 5 WHERE id = 'l1'") }
    }

    @Test
    fun labelNumbersAreNeverReused() {
        db.exec("UPDATE label_counter SET last_value = 5")
        rejected("counter going down") { db.exec("UPDATE label_counter SET last_value = 4") }
        rejected("counter deleted") { db.exec("DELETE FROM label_counter") }
    }

    @Test
    fun cardUidsAreUppercaseAndValuesValid() {
        rejected("lowercase uid") {
            db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c1', 'u1', '04a1b2c3', 'ACTIVE', 0)")
        }
        rejected("bad card status") {
            db.exec("INSERT INTO id_cards (id, user_id, uid, status, issued_at) VALUES ('c2', 'u1', '04A1B2C3', 'STOLEN', 0)")
        }
        rejected("bad user role") {
            db.exec("INSERT INTO users (id, name, role, status, created_at) VALUES ('u9', 'X', 'OWNER', 'ACTIVE', 0)")
        }
    }
}
