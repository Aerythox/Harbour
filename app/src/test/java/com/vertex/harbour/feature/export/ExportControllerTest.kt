package com.vertex.harbour.feature.export

import com.vertex.harbour.core.data.DataExporter
import com.vertex.harbour.core.data.ExportResult
import com.vertex.harbour.core.data.ItemSummary
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class ExportControllerTest {

    private val admin = User("admin-1", "Test Admin", UserRole.Admin)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val exporter = FakeExporter()

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun opensWithLastExportAndCounts() {
        exporter.last = Instant.parse("2026-12-06T07:00:00Z")
        val controller = ExportController(admin, exporter, scope)

        val state = controller.state.value
        assertEquals(true, state.loaded)
        assertEquals(exporter.last, state.lastExportAt)
        assertEquals(ItemSummary(5, 2, 1, 0), state.summary)
    }

    @Test
    fun aSuccessfulExportIsSharedOnceAndRefreshesTheScreen() = runBlocking {
        val controller = ExportController(admin, exporter, scope)
        val shared = async(Dispatchers.Unconfined) { controller.shares.first() }
        exporter.summary = ItemSummary(6, 2, 1, 0)

        controller.export()

        assertEquals(EXPORTED_AT, shared.await().at)
        val state = controller.state.value
        assertFalse(state.preparing)
        assertEquals(EXPORTED_AT, state.lastExportAt)
        assertEquals(6, state.summary!!.total)
        assertEquals(listOf(admin), exporter.exportedBy)
    }

    @Test
    fun aFailedExportShowsSuesCopyAndKeepsTheOldDate() {
        exporter.fail = true
        val controller = ExportController(admin, exporter, scope)

        controller.export()

        val state = controller.state.value
        assertFalse(state.preparing)
        assertNull(state.lastExportAt)
        assertEquals("Couldn't prepare the export. Nothing on the phone was changed. Try again.", state.error)
    }

    @Test
    fun countsThatFailToLoadAreLeftOut() {
        exporter.failSummary = true
        val controller = ExportController(admin, exporter, scope)

        assertNull(controller.state.value.summary)
        assertEquals(true, controller.state.value.loaded)
    }

    @Test
    fun lastExportWording() {
        val zone = ZoneId.of("Asia/Manila") // UTC+8
        val now = Instant.parse("2026-12-07T07:30:00Z") // 15:30 local, 7 Dec

        assertEquals("Never exported", lastExportText(null, now, zone))
        assertEquals("Last export prepared: today at 15:02", lastExportText(Instant.parse("2026-12-07T07:02:00Z"), now, zone))
        assertEquals("Last export prepared: yesterday at 09:10", lastExportText(Instant.parse("2026-12-06T01:10:00Z"), now, zone))
        assertEquals("Last export prepared: 3 Dec at 15:02", lastExportText(Instant.parse("2026-12-03T07:02:00Z"), now, zone))
        // 23:30 UTC on 6 Dec is already 07:30 on 7 Dec here: local days, not UTC days.
        assertEquals("Last export prepared: today at 07:30", lastExportText(Instant.parse("2026-12-06T23:30:00Z"), now, zone))
    }

    @Test
    fun summaryWording() {
        assertEquals("No items registered yet.", summaryText(ItemSummary(0, 0, 0, 0)))
        assertEquals("1 item registered: 0 held, 0 unverified, 0 missing", summaryText(ItemSummary(1, 0, 0, 0)))
        assertEquals("12 items registered: 3 held, 1 unverified, 0 missing", summaryText(ItemSummary(12, 3, 1, 0)))
    }

    private class FakeExporter : DataExporter {
        var last: Instant? = null
        var summary = ItemSummary(5, 2, 1, 0)
        var fail = false
        var failSummary = false
        val exportedBy = mutableListOf<User>()

        override suspend fun exportData(admin: User): ExportResult {
            if (fail) throw IOException("disk full")
            exportedBy += admin
            last = EXPORTED_AT
            return ExportResult(File("harbour.db"), File("harbour-items.csv"), summary.total, EXPORTED_AT)
        }

        override suspend fun lastExportAt(): Instant? = last

        override suspend fun itemSummary(): ItemSummary {
            if (failSummary) throw IOException("locked")
            return summary
        }
    }

    private companion object {
        val EXPORTED_AT: Instant = Instant.parse("2026-12-07T07:02:00Z")
    }
}
