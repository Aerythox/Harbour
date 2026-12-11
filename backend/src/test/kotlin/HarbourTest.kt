package com.vertex.harbour

import com.vertex.harbour.directus.str
import com.vertex.harbour.domain.CardCheck
import com.vertex.harbour.domain.ConfirmResult
import com.vertex.harbour.domain.Directory
import com.vertex.harbour.domain.Harbour
import com.vertex.harbour.domain.NameRules
import com.vertex.harbour.domain.Person
import com.vertex.harbour.domain.RegisterResult
import com.vertex.harbour.domain.Role
import com.vertex.harbour.domain.ScanResult
import com.vertex.harbour.domain.SessionNotOpen
import com.vertex.harbour.domain.CardRule
import com.vertex.harbour.domain.cardNumberCandidates
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HarbourTest {
    private val db = FakeDirectus().apply { seed() }
    private val clock = MutableClock()
    private val names = NameRules(listOf("Trainee", "temp"))
    private val directory = Directory(db, names, clock, ZoneOffset.UTC, TestCompany)
    private val harbour = Harbour(db, clock, TestCompany.tables)

    private fun person(uid: String) = runBlocking { (directory.checkCard(uid) as CardCheck.Valid).person }
    private fun itemRow(id: String) = db.rows("acme_harbour_items").single { it.str("id") == id }
    private fun events() = db.rows("acme_harbour_audit_log").map { it.str("event_type") }

    @Test
    fun namesStripTagsTitleCaseAndFallBack() {
        assertEquals("Alex P." to "Alex", names.names("alex", "PARKER", null))
        assertEquals("Sam R." to "Sam", names.names("Trainee", "sam rivera", null))
        assertEquals("Kim" to "Kim", names.names("kim", "temp", null))
        assertEquals("Card holder" to "Card holder", names.names("Trainee", null, null))
        assertEquals("Boss Person" to "Boss", names.names("x", "y", "Boss Person"))
    }

    @Test
    fun cardNumbersTryBothByteOrders() {
        assertEquals(listOf("77705923", "3283263748"), cardNumberCandidates("04:a1:b2:c3", listOf(CardRule.UID32_BE, CardRule.UID32_LE)))
        assertEquals(emptyList(), cardNumberCandidates("xyz", CardRule.entries))
    }

    @Test
    fun cardChecks() = runBlocking<Unit> {
        val alex = directory.checkCard(ALEX_UID)
        assertIs<CardCheck.Valid>(alex)
        assertEquals(Person(HOLDER_ALEX, "Alex P.", "Alex", Role.ADMIN), alex.person)
        assertEquals(Role.USER, (directory.checkCard(SAM_UID) as CardCheck.Valid).person.role)
        assertEquals(CardCheck.NotActive, directory.checkCard("000003EA")) // cardholder inactive
        assertEquals(CardCheck.NotActive, directory.checkCard("000003EB")) // card expired 2026-06-30
        assertEquals(CardCheck.NotActive, directory.checkCard("0000FFFF")) // unknown

        db.rows("acme_harbour_people") += row("cardholder_id" to HOLDER_SAM, "role" to "USER", "status" to "INACTIVE")
        assertEquals(CardCheck.HarbourPaused, directory.checkCard(SAM_UID))
    }

    @Test
    fun takeAndConfirmWritesTheAuditRowLast() = runBlocking<Unit> {
        val sam = person(SAM_UID)
        val session = harbour.open(sam, DEVICE)
        assertIs<ScanResult.Added>(harbour.scan(session.id, DEVICE, "INV-000001"))
        assertIs<ScanResult.Already>(harbour.scan(session.id, DEVICE, "INV-000001"))

        db.writes.clear()
        assertIs<ConfirmResult.Confirmed>(harbour.confirm(session.id, DEVICE, sam))

        assertEquals("HELD", itemRow("i1").str("status"))
        assertEquals(HOLDER_SAM, itemRow("i1").str("holder_cardholder_id"))
        assertEquals("create acme_harbour_audit_log SESSION_CONFIRMED", db.writes.last())
        assertEquals("update acme_harbour_sessions", db.writes.first())
    }

    @Test
    fun onlyTheOpenerCanConfirm() = runBlocking<Unit> {
        val session = harbour.open(person(SAM_UID), DEVICE)
        harbour.scan(session.id, DEVICE, "INV-000001")
        assertEquals(ConfirmResult.WrongCard, harbour.confirm(session.id, DEVICE, person(ALEX_UID)))
    }

    @Test
    fun anItemChangedAfterScanningIsAConflict() = runBlocking<Unit> {
        val session = harbour.open(person(SAM_UID), DEVICE)
        harbour.scan(session.id, DEVICE, "INV-000001")
        val index = db.rows("acme_harbour_items").indexOfFirst { it.str("id") == "i1" }
        db.rows("acme_harbour_items")[index] = item("i1", "INV-000001", "Cordless drill", "HELD", HOLDER_ALEX, null)

        assertEquals(ConfirmResult.Conflict(listOf("i1")), harbour.confirm(session.id, DEVICE, person(SAM_UID)))
        assertEquals("OPEN", db.rows("acme_harbour_sessions").single().str("status"))
    }

    @Test
    fun storeBarcodePicksAddsTheLastOneAndThenSaysAllListed() = runBlocking<Unit> {
        val session = harbour.open(person(SAM_UID), DEVICE)
        val pick = harbour.scan(session.id, DEVICE, "4800000000017")
        assertIs<ScanResult.Pick>(pick)
        assertEquals(listOf("i1", "i2"), pick.units.map { it.id })

        harbour.scan(session.id, DEVICE, "INV-000002")
        assertIs<ScanResult.Added>(harbour.scan(session.id, DEVICE, "4800000000017")) // only i1 left
        assertEquals(ScanResult.AllListed(2), harbour.scan(session.id, DEVICE, "4800000000017"))
    }

    @Test
    fun theServerExpiresOverdueSessionsAndTakesBecomeUnverified() = runBlocking<Unit> {
        val sam = person(SAM_UID)
        val session = harbour.open(sam, DEVICE)
        harbour.scan(session.id, DEVICE, "INV-000001")

        clock.now = clock.now.plusSeconds(185) // within the 10 s grace: still open
        harbour.expireOverdue()
        assertEquals("OPEN", db.rows("acme_harbour_sessions").single().str("status"))

        clock.now = clock.now.plusSeconds(10)
        assertFailsWith<SessionNotOpen> { harbour.confirm(session.id, DEVICE, sam) }
        assertEquals("EXPIRED", db.rows("acme_harbour_sessions").single().str("status"))
        assertEquals("UNVERIFIED", itemRow("i1").str("status"))
        assertEquals(HOLDER_SAM, itemRow("i1").str("holder_cardholder_id"))
        assertEquals("SESSION_EXPIRED", events().last())
    }

    @Test
    fun openingExpiresALeftoverSessionOnTheSamePhone() = runBlocking<Unit> {
        val first = harbour.open(person(SAM_UID), DEVICE)
        harbour.open(person(ALEX_UID), DEVICE)
        val statuses = db.rows("acme_harbour_sessions").associate { it.str("id") to it.str("status") }
        assertEquals("EXPIRED", statuses[first.id])
        assertEquals(1, statuses.values.count { it == "OPEN" })
    }

    @Test
    fun repairFinishesACloseThatCrashedBeforeItsAuditRow() = runBlocking<Unit> {
        val sam = person(SAM_UID)
        val session = harbour.open(sam, DEVICE)
        harbour.scan(session.id, DEVICE, "INV-000001")
        // Simulate a crash after step 1 (session closed) but before the items and the audit row.
        val index = db.rows("acme_harbour_sessions").indexOfFirst { it.str("id") == session.id }
        db.rows("acme_harbour_sessions")[index] = kotlinx.serialization.json.JsonObject(
            db.rows("acme_harbour_sessions")[index] + row("status" to "CONFIRMED", "closed_at" to clock.now.toString()),
        )

        assertEquals(1, harbour.repair())
        assertEquals("HELD", itemRow("i1").str("status"))
        assertEquals("SESSION_CONFIRMED", events().last())
        assertEquals(0, harbour.repair()) // idempotent
    }

    @Test
    fun registeringRaisesTheCounterAndLogs() = runBlocking<Unit> {
        val result = harbour.register(" Ladder ", null, person(ALEX_UID))
        assertIs<RegisterResult.Registered>(result)
        assertEquals("INV-000003", result.item.code)
        assertEquals(3L, db.rows("acme_harbour_label_counter").single().str("last_value")!!.toLong())
        assertEquals("ITEM_REGISTERED", events().last())
        assertIs<RegisterResult.InvalidBarcode>(harbour.register("Box", "INV-000009", person(ALEX_UID)))
        assertFailsWith<IllegalArgumentException> { harbour.register("Box", null, person(SAM_UID)) }
    }

    @Test
    fun apiRejectsUnknownPhonesAndSignsInCards() = testApplication {
        application {
            harbourModule(db, Config(mapOf("HARBOUR_DEVICE_KEYS" to "$DEVICE=test-key", "HARBOUR_COMPANY_FILE" to EXAMPLE_COMPANY_FILE)), clock, background = false)
        }
        val denied = client.post("/api/v1/cards/tap") { contentType(ContentType.Application.Json); setBody("""{"uid":"$ALEX_UID"}""") }
        assertEquals(HttpStatusCode.Unauthorized, denied.status)

        val ok = client.post("/api/v1/cards/tap") {
            header("Authorization", "Bearer test-key"); contentType(ContentType.Application.Json); setBody("""{"uid":"$ALEX_UID"}""")
        }
        assertEquals(HttpStatusCode.OK, ok.status)
        val body = ok.bodyAsText()
        assertTrue("\"display_name\":\"Alex P.\"" in body && "\"result\":\"SIGNED_IN\"" in body, body)
    }

    @Test
    fun unreachableDirectusIsReportedToThePhone() = testApplication {
        application { harbourModule(db, Config(mapOf("HARBOUR_DEVICE_KEYS" to "$DEVICE=test-key", "HARBOUR_COMPANY_FILE" to EXAMPLE_COMPANY_FILE)), clock, background = false) }
        db.unreachable = true
        val response = client.post("/api/v1/cards/tap") {
            header("Authorization", "Bearer test-key"); contentType(ContentType.Application.Json); setBody("""{"uid":"$ALEX_UID"}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertTrue("SERVER_UNREACHABLE" in response.bodyAsText())
    }
}
