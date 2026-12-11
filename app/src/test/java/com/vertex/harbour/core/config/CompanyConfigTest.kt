package com.vertex.harbour.core.config

import com.vertex.harbour.core.sync.direct.CardNumbers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompanyConfigTest {
    private object Example {
        val text: String get() =
            listOf("../harbour-company.example.json", "harbour-company.example.json").map { java.io.File(it) }.first { it.exists() }.readText()
    }

    private fun refused(edit: JSONObject.() -> Unit): String {
        val json = JSONObject(Example.text).apply(edit).toString()
        return assertThrows(IllegalArgumentException::class.java) { CompanyConfig.parse(json) }.message!!
    }

    @Test fun theExampleParsesIntoTablesPeopleRulesAndTags() {
        val c = TestCompany
        assertEquals("acme_harbour_items", c.tables.items)
        assertEquals("acme_harbour_sync_ops", c.tables.ops)
        assertEquals("acme_cardholders", c.holders.collection)
        assertEquals(null, c.holders.department)
        assertEquals("card_number", c.cards.number)
        assertEquals(CardRule.entries, c.cardRules)
        assertEquals(listOf("Trainee"), c.nameTags)
        assertEquals("Acme · Tool room", c.placeLabel)
    }

    @Test fun badFilesAreRefusedNamingTheFieldNotTheValue() {
        assertTrue(refused { put("directusUrl", "x") }.contains("unknown field(s) directusUrl"))
        assertTrue(refused { getJSONObject("people").getJSONObject("cards").remove("number") }.contains("number is missing"))
        assertTrue(refused { put("cardRules", JSONArray(listOf("MAGIC"))) }.contains("unknown rule"))
        assertTrue(refused { put("cardRules", JSONArray()) }.contains("at least one rule"))
        assertTrue(refused { put("labelPrefix", "TAG") }.contains("labelPrefix"))
        assertTrue(refused { put("schemaVersion", 2) }.contains("schemaVersion"))
        // A column name can't smuggle anything into a query.
        val sneaky = refused { getJSONObject("people").getJSONObject("holders").put("firstName", "first_name,pin") }
        assertTrue(sneaky.contains("plain table or column name"))
        assertTrue(!sneaky.contains("first_name,pin"))
    }

    @Test fun anEmptyPlaceLabelIsNone() {
        val json = JSONObject(Example.text).apply { getJSONObject("company").put("placeLabel", " ") }.toString()
        assertEquals(null, CompanyConfig.parse(json).placeLabel)
    }

    @Test fun cardCandidatesFollowTheConfiguredRulesInOrder() {
        // Made-up UID 04A1B2C3: Wiegand 17841220, UID32 LE 3283263748, UID32 BE 77705923.
        assertEquals(listOf("77705923", "17841220"), CardNumbers.candidates("04A1B2C3", listOf(CardRule.UID32_BE, CardRule.WIEGAND26_LE)))
        assertEquals(listOf("17841220"), CardNumbers.candidates("04A1B2C3", listOf(CardRule.WIEGAND26_LE)))
        assertEquals(emptyList<String>(), CardNumbers.candidates("E90300", listOf(CardRule.UID32_LE)))
    }
}
