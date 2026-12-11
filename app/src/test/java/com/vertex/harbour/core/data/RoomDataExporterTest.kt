package com.vertex.harbour.core.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase.addUser
import com.vertex.harbour.core.db.TestDatabase.putItem
import com.vertex.harbour.core.db.mapOfJson
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Admin export against a real database file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomDataExporterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manila = ZoneId.of("Asia/Manila")
    private val clock = MutableClock(Instant.parse("2026-12-07T07:02:00Z")) // 15:02 in Manila
    private val ana = User("u1", "Ana", UserRole.Regular)
    private val admin = User("a1", "Admin", UserRole.Admin)
    private lateinit var db: HarbourDatabase
    private lateinit var exportDir: File
    private lateinit var exporter: RoomDataExporter

    @Before
    fun setUp() {
        context.deleteDatabase(HarbourDatabase.NAME)
        db = HarbourDatabase.open(context, seedDebugData = false)
        db.addUser(ana)
        db.addUser(admin)
        exportDir = File(context.cacheDir, "exports")
        exporter = RoomDataExporter(db, context.getDatabasePath(HarbourDatabase.NAME), exportDir, clock, manila)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(HarbourDatabase.NAME)
    }

    @Test
    fun exportWritesACsvAndAConsistentDatabaseCopyThenLogs() = runBlocking {
        assertNull(exporter.lastExportAt())
        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Held, holder = ana), at = clock.millis())
        db.putItem(Item("i2", "INV-000002", "Scissors, blue", ItemStatus.Available), productBarcode = "4800016644801")

        val result = exporter.exportData(admin)

        assertEquals("harbour-2026-12-07_1502.db", result.databaseFile.name)
        assertEquals("harbour-items-2026-12-07_1502.csv", result.csvFile.name)
        assertEquals(2, result.itemCount)

        val csv = result.csvFile.readText(Charsets.UTF_8)
        assertTrue("UTF-8 BOM", csv.startsWith("﻿"))
        val lines = csv.removePrefix("﻿").split("\r\n").filter { it.isNotEmpty() }
        assertEquals("code,name,status,holder,since,product_barcode,item_id,removed_at,removed_reason", lines[0])
        assertEquals("INV-000001,Drill,HELD,Ana,2026-12-07 15:02,,i1,,", lines[1])
        assertTrue(lines[2].startsWith("INV-000002,\"Scissors, blue\",AVAILABLE,,"))
        assertTrue(lines[2].endsWith(",4800016644801,i2,,"))

        // The copy opens on its own and holds the data; the export row comes after it, by design.
        SQLiteDatabase.openDatabase(result.databaseFile.path, null, SQLiteDatabase.OPEN_READONLY).use { copy ->
            copy.rawQuery("SELECT COUNT(*) FROM items", null).use { it.moveToFirst(); assertEquals(2, it.getInt(0)) }
            copy.rawQuery("SELECT COUNT(*) FROM audit_log WHERE event_type = 'DATA_EXPORTED'", null).use {
                it.moveToFirst(); assertEquals(0, it.getInt(0))
            }
        }

        assertEquals(clock.instant(), exporter.lastExportAt())
        val logged = db.auditDao().latest("DATA_EXPORTED")!!
        assertEquals("a1", logged.actorUserId)
        assertEquals("Asia/Manila", mapOfJson(logged.details)["timezone"])
    }

    @Test
    fun aNewExportReplacesThePreviousFiles() = runBlocking {
        val first = exporter.exportData(admin)
        clock.now = clock.now.plusSeconds(3600)

        val second = exporter.exportData(admin)

        assertFalse(first.csvFile.exists())
        assertFalse(first.databaseFile.exists())
        assertEquals(setOf(second.csvFile.name, second.databaseFile.name), exportDir.list()!!.toSet())
        assertEquals(clock.instant(), exporter.lastExportAt())
    }

    @Test
    fun itemSummaryCountsByStatus() = runBlocking {
        assertEquals(ItemSummary(0, 0, 0, 0), exporter.itemSummary())

        db.putItem(Item("i1", "INV-000001", "Drill", ItemStatus.Held, holder = ana))
        db.putItem(Item("i2", "INV-000002", "Tape", ItemStatus.Unverified, holder = ana))
        db.putItem(Item("i3", "INV-000003", "Projector", ItemStatus.Missing))
        db.putItem(Item("i4", "INV-000004", "Stapler", ItemStatus.Available))
        db.putItem(Item("i5", "INV-000005", "Scissors", ItemStatus.Held, holder = ana))

        assertEquals(ItemSummary(total = 5, held = 2, unverified = 1, missing = 1), exporter.itemSummary())
    }

    @Test
    fun csvCellsCannotRunAsFormulas() {
        assertEquals("'=HYPERLINK(\"x\")".let { "\"" + it.replace("\"", "\"\"") + "\"" }, ItemCsv.cell("=HYPERLINK(\"x\")"))
        assertEquals("'+1", ItemCsv.cell("+1"))
        assertEquals("'-1", ItemCsv.cell("-1"))
        assertEquals("'@SUM", ItemCsv.cell("@SUM"))
        assertEquals("Plain", ItemCsv.cell("Plain"))
        assertEquals("\"a\"\"b\"", ItemCsv.cell("a\"b"))
    }
}
