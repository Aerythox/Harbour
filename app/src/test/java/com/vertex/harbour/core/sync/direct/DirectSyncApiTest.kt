package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.config.TestCompany

import com.vertex.harbour.core.sync.OpPayloads
import com.vertex.harbour.core.sync.OpResult
import com.vertex.harbour.core.sync.PushReply
import com.vertex.harbour.core.sync.SyncFailure
import com.vertex.harbour.core.sync.SyncOp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Made-up people and cards only. Runs on Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DirectSyncApiTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-10T09:00:00Z"), ZoneOffset.UTC)
    private lateinit var db: FakeDirectus
    private lateinit var api: DirectSyncApi
    private var seq = 0L

    private val alex = "holder-alex"
    private val sam = "holder-sam"

    @Before fun setUp() {
        db = FakeDirectus()
        db.rows("acme_harbour_devices") += row("id" to DEVICE, "name" to "Test phone", "directus_user" to "phone-user-1")
        api = DirectSyncApi(db, { "h($it)" }, clock, ZoneOffset.UTC, TestCompany, preServerLabels = { 2 })
    }

    private fun op(type: String, payload: String, actor: String? = alex, at: Long = 1_000) =
        SyncOp("op-${++seq}", seq, type, payload, actor, at)

    private fun register(id: String, code: String) = op(OpPayloads.ITEM_REGISTERED, OpPayloads.itemRegistered(id, code, "Drill", null))

    private fun results(reply: PushReply) = (reply as PushReply.Results).results

    private fun item(id: String) = db.rows("acme_harbour_items").single { it.str("id") == id }

    @Test fun registerUsesReservedPreServerCodesAndWritesTheLedgerLast() = runBlocking {
        val reply = api.pushOps(listOf(register("i1", "INV-000001"), register("i2", "INV-000002")))

        assertEquals(listOf(OpResult.APPLIED, OpResult.APPLIED), results(reply).values.toList())
        assertEquals("INV:0", db.rows("acme_harbour_label_blocks").single().str("block_key")) // codes 1..100 reserved
        val ledger = db.rows("acme_harbour_sync_ops")
        assertEquals(listOf("$DEVICE:1", "$DEVICE:2"), ledger.map { it.str("device_seq") })
        assertEquals("2026-12-10T09:00:00Z", db.rows("acme_harbour_devices").single().str("last_sync_at"))
        assertEquals("1970-01-01T00:00:01Z", item("i1").str("created_at")) // ISO UTC
    }

    @Test fun aLabelOutsideThisPhonesBlocksIsRejected() = runBlocking {
        val reply = api.pushOps(listOf(register("i9", "INV-000250")))
        assertEquals(OpResult.REJECTED, results(reply).values.single())
        assertTrue(db.rows("acme_harbour_items").isEmpty())
    }

    @Test fun aQrCodeNeedsNoLeaseAndTheSameQrFromAnotherItemIsAConflict() = runBlocking {
        val mine = register("i1", "ASSET-7781")
        assertEquals(OpResult.APPLIED, results(api.pushOps(listOf(mine)))[mine.opId])
        assertEquals("ASSET-7781", item("i1").str("code"))

        // Another phone registered the same QR offline as a different item.
        val theirs = register("i2", "ASSET-7781")
        val reply = api.pushOps(listOf(theirs)) as PushReply.Results
        assertEquals(OpResult.CONFLICT, reply.results[theirs.opId])
        assertEquals("i1", db.rows("acme_harbour_sync_ops").last().getJSONObject("conflict").str("existing_item_id"))
        assertEquals(1, db.rows("acme_harbour_items").size)

        val bad = register("i3", "Inv-777")
        assertEquals(OpResult.REJECTED, results(api.pushOps(listOf(bad)))[bad.opId])
    }

    @Test fun aRetryAfterACrashBeforeTheLedgerChangesNothingTwice() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001")))
        val take = op(OpPayloads.ITEM_CHANGED, OpPayloads.itemChanged("i1", "s1", "TAKE", "AVAILABLE", null, "HELD", alex))
        db.failNextCreateIn = "acme_harbour_sync_ops" // effects written, ledger row lost
        assertThrows(SyncFailure.Network::class.java) { runBlocking { api.pushOps(listOf(take)) } }
        assertEquals("HELD", item("i1").str("status"))

        val reply = api.pushOps(listOf(take))
        assertEquals(OpResult.APPLIED, results(reply)[take.opId])
        assertEquals(2, db.rows("acme_harbour_sync_ops").size)

        // A plain resend of an op already in the ledger reports the stored result.
        assertEquals(OpResult.APPLIED, results(api.pushOps(listOf(take)))[take.opId])
        assertEquals(2, db.rows("acme_harbour_sync_ops").size)
    }

    @Test fun aReinstalledPhoneWhoseNumberingRestartedIsAskedToRenumber() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001"), register("i2", "INV-000002")))
        // After a reinstall the phone starts at seq 1 again, with a new op.
        val fresh = SyncOp("op-new", 1, OpPayloads.ITEM_REGISTERED, OpPayloads.itemRegistered("i3", "QR-RIVET", "Riveter", null), alex, 5_000)
        assertEquals(PushReply.Rebase(2), api.pushOps(listOf(fresh)))
        assertEquals(2, db.rows("acme_harbour_sync_ops").size) // nothing applied

        val renumbered = fresh.copy(seq = 3)
        assertEquals(OpResult.APPLIED, results(api.pushOps(listOf(renumbered)))["op-new"])
        assertEquals("QR-RIVET", item("i3").str("code"))
    }

    @Test fun itemsArePulledWithZonelessTimesReadAsUtc() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001")))
        item("i1").put("created_at", "2026-12-11T02:03:18").put("status", "HELD").put("holder_cardholder_id", sam)
        val pulled = api.items().single()
        assertEquals("INV-000001", pulled.code)
        assertEquals("HELD", pulled.status)
        assertEquals(sam, pulled.holderId)
        assertEquals(Instant.parse("2026-12-11T02:03:18Z").toEpochMilli(), pulled.createdAt)
    }

    @Test fun aGapAsksForTheMissingOps() = runBlocking {
        val first = register("i1", "INV-000001")
        val second = register("i2", "INV-000002")
        assertEquals(PushReply.ResendFrom(1), api.pushOps(listOf(second)))
        assertEquals(2, results(api.pushOps(listOf(first, second))).size)
    }

    @Test fun aChangeOnADifferentItemStateIsAConflict() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001")))
        item("i1").put("status", "HELD").put("holder_cardholder_id", sam) // edited in Directus by hand

        val take = op(OpPayloads.ITEM_CHANGED, OpPayloads.itemChanged("i1", "s1", "TAKE", "AVAILABLE", null, "HELD", alex))
        val reply = api.pushOps(listOf(take)) as PushReply.Results
        assertEquals(OpResult.CONFLICT, reply.results[take.opId])
        assertEquals(1, reply.conflicts)
        assertEquals(sam, item("i1").str("holder_cardholder_id"))
        val conflict = db.rows("acme_harbour_sync_ops").last().getJSONObject("conflict")
        assertEquals(sam, conflict.getJSONObject("server").str("who"))
    }

    @Test fun sessionsAreRecordedOnceWithLineKeys() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001")))
        val session = JSONObject()
            .put("session_id", "s1").put("outcome", "CONFIRMED").put("opener_cardholder_id", alex)
            .put("opened_at", 1_000).put("expires_at", 61_000).put("closed_at", 30_000)
            .put("lines", JSONArray().put(JSONObject().put("id", "l1").put("item_id", "i1").put("action", "TAKE")
                .put("status_at_scan", "AVAILABLE").put("prev_holder_cardholder_id", JSONObject.NULL).put("scanned_at", 2_000)))
        val recorded = op(OpPayloads.SESSION_RECORDED, session.toString())
        api.pushOps(listOf(recorded))

        assertEquals("CONFIRMED", db.rows("acme_harbour_sessions").single().str("status"))
        assertEquals("s1:i1", db.rows("acme_harbour_session_items").single().str("line_key"))
        val audit = db.rows("acme_harbour_audit_log").map { it.str("event_type") }
        assertEquals(listOf("ITEM_REGISTERED", "SESSION_CONFIRMED"), audit)
    }

    @Test fun backfilledItemsArriveInTheirCurrentStateAfterEarlierOps() = runBlocking {
        // An old item changed hands before it was ever uploaded: the change can't apply yet...
        val take = op(OpPayloads.ITEM_CHANGED, OpPayloads.itemChanged("old", "s1", "TAKE", "AVAILABLE", null, "HELD", alex))
        val backfill = op(
            OpPayloads.ITEM_REGISTERED,
            JSONObject(OpPayloads.itemRegistered("old", "INV-000002", "Saw", null)).put("backfill", true)
                .put("status", "HELD").put("holder_cardholder_id", alex).put("status_changed_at", 5_000).put("is_deleted", false)
                .toString(),
            actor = null,
        )
        val reply = api.pushOps(listOf(take, backfill))

        // ...so it's accepted as a no-op, and the backfill brings the item as it is now.
        assertEquals(listOf(OpResult.APPLIED, OpResult.APPLIED), results(reply).values.toList())
        assertEquals("HELD", item("old").str("status"))
        assertEquals(alex, item("old").str("holder_cardholder_id"))
    }

    @Test fun removeAndRestoreSetAndClearTheFiveColumns() = runBlocking {
        api.pushOps(listOf(register("i1", "INV-000001")))
        api.pushOps(listOf(op(OpPayloads.ITEM_REMOVED, OpPayloads.itemRemoved("i1", "AVAILABLE", "BROKEN", "cracked"))))
        assertTrue(item("i1").bool("is_deleted"))
        assertEquals("BROKEN", item("i1").str("deleted_reason"))
        assertEquals("cracked", item("i1").str("deleted_note"))
        assertEquals(alex, item("i1").str("deleted_by_cardholder_id"))

        api.pushOps(listOf(op(OpPayloads.ITEM_RESTORED, OpPayloads.itemRestored("i1"))))
        assertFalse(item("i1").bool("is_deleted"))
        listOf("deleted_at", "deleted_by_cardholder_id", "deleted_reason", "deleted_note").forEach { assertEquals(null, item("i1").str(it)) }
    }

    @Test fun personSetCreatesThenUpdatesTheHarbourRow() = runBlocking {
        api.pushOps(listOf(op("PERSON_SET", JSONObject().put("cardholder_id", sam).put("role", "ADMIN").toString())))
        val person = db.rows("acme_harbour_people").single()
        assertEquals("ADMIN", person.str("role")); assertEquals("ACTIVE", person.str("status"))

        api.pushOps(listOf(op("PERSON_SET", JSONObject().put("cardholder_id", sam).put("status", "INACTIVE").toString())))
        assertEquals("ADMIN", person.str("role")); assertEquals("INACTIVE", db.rows("acme_harbour_people").single().str("status"))
    }

    @Test fun labelLeasesTakeTheNextFreeBlockEvenWhenAnotherPhoneWins() = runBlocking {
        assertEquals(101L, api.leaseLabels().firstValue) // block 0 reserved for pre-server codes
        // Another phone (its own Directus user and device row) leases next.
        db.rows("acme_harbour_devices") += row("id" to "device-2", "name" to "Phone 2", "directus_user" to "phone-user-2")
        val other = DirectSyncApi(FakeView(db, "phone-user-2"), { it }, clock, ZoneOffset.UTC, TestCompany)
        assertEquals(201L, other.leaseLabels().firstValue)
        assertEquals(301L, api.leaseLabels().firstValue)
        assertEquals(listOf("INV:0", "INV:1", "INV:2", "INV:3"), db.rows("acme_harbour_label_blocks").map { it.str("block_key") })
    }

    @Test fun theCardListHasHashedNumbersAndShortNamesOnly() = runBlocking {
        db.rows("acme_cardholders") += listOf(
            row("id" to alex, "first_name" to "alex", "last_name" to "parker", "status" to "Active", "deleted_at" to null),
            row("id" to sam, "first_name" to "Trainee", "last_name" to "Sam Rivera", "status" to "Active", "deleted_at" to null),
            row("id" to "holder-gone", "first_name" to "Jo", "last_name" to "Lee", "status" to "Inactive", "deleted_at" to null),
        )
        db.rows("acme_cards") += listOf(
            row("id" to "c1", "cardholder_id" to alex, "card_number" to "077705923", "print_number" to "1234",
                "status" to "Active", "valid_from" to "2026-01-01", "valid_until" to "2027-01-01", "deleted_at" to null),
            row("id" to "c2", "cardholder_id" to sam, "card_number" to "1001", "print_number" to null,
                "status" to "Active", "valid_from" to null, "valid_until" to null, "deleted_at" to null),
            row("id" to "c3", "cardholder_id" to "holder-gone", "card_number" to "1002", "print_number" to null,
                "status" to "Active", "valid_from" to null, "valid_until" to null, "deleted_at" to null),
            row("id" to "c4", "cardholder_id" to sam, "card_number" to "1003", "print_number" to null,
                "status" to "Active", "valid_from" to "2026-01-01", "valid_until" to "2026-06-30", "deleted_at" to null),
        )
        db.rows("acme_harbour_people") += row("cardholder_id" to alex, "role" to "ADMIN", "status" to "ACTIVE", "display_name" to null)

        val cards = api.cardCache()
        // The configured number column only, without leading zeros; other number columns are ignored.
        assertEquals(setOf("h(77705923)", "h(1001)"), cards.map { it.cardHash }.toSet())
        val alexCard = cards.first { it.cardholderId == alex }
        assertEquals("Alex P.", alexCard.displayName); assertEquals("Alex", alexCard.greetingName); assertEquals("ADMIN", alexCard.role)
        assertEquals(Instant.parse("2027-01-01T23:59:59.999Z").toEpochMilli(), alexCard.validUntil)
        assertEquals("Sam R.", cards.first { it.cardholderId == sam }.displayName)
        assertEquals("2026-12-10T09:00:00Z", db.rows("acme_harbour_devices").single().str("card_cache_at"))
    }

    @Test fun aPhoneWithNoDeviceRowIsRefused() {
        db.currentUser = "someone-else"
        assertThrows(SyncFailure.Unauthorized::class.java) { runBlocking { api.leaseLabels() } }
    }

    @Test fun aTapBecomesItsWiegandNumber() {
        // Made-up UID: bytes 04 A1 B2 C3 -> site 0xB2 = 178, card 0xA104 = 41220.
        assertEquals("17841220", CardNumbers.fromUid("04A1B2C3"))
        assertEquals("1", CardNumbers.fromUid("010000")) // site 0: no leading zeros
        // site+card, then the whole 4-byte UID reversed and as shown.
        assertEquals(listOf("17841220", "3283263748", "77705923"), CardNumbers.candidates("04:a1:b2:c3"))
        assertEquals(listOf("1001"), CardNumbers.candidates("E90300")) // not 4 bytes: site+card only
        assertEquals(emptyList<String>(), CardNumbers.candidates("XYZ"))
        assertEquals(null, CardNumbers.fromUid("04A1"))
        assertEquals("12345", CardNumbers.normalise(" 0012345 "))
        assertEquals(null, CardNumbers.normalise("12A45"))
    }

    /** The same tables seen through another phone's Directus user. */
    private class FakeView(private val db: FakeDirectus, private val user: String) : DirectusApi by db {
        override suspend fun list(collection: String, filter: JSONObject?, fields: List<String>, sort: String?, limit: Int): List<JSONObject> {
            val before = db.currentUser
            db.currentUser = user
            return try { db.list(collection, filter, fields, sort, limit) } finally { db.currentUser = before }
        }
    }

    private companion object {
        const val DEVICE = "device-1"
    }
}
