package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Files made by one export, ready for the share sheet. */
data class ExportResult(val databaseFile: File, val csvFile: File, val itemCount: Int, val at: Instant)

/** Admin "Export data": the only backup while Harbour runs on one phone. */
interface DataExporter {
    /**
     * Writes harbour-YYYY-MM-DD_HHMM.db (a consistent copy of the database) and
     * harbour-items-YYYY-MM-DD_HHMM.csv, deleting the previous export's files. Then writes a
     * DATA_EXPORTED audit row, so a failed export is never logged as done. Throws IOException on failure.
     */
    suspend fun exportData(admin: User): ExportResult

    /** When the last export succeeded, or null if never ("Never exported"). */
    suspend fun lastExportAt(): Instant?

    /** Live counts for the Export screen. total == 0 means "No items registered yet." One query. */
    suspend fun itemSummary(): ItemSummary
}

/** Item counts by status. Available items are total - held - unverified - missing. */
data class ItemSummary(val total: Int, val held: Int, val unverified: Int, val missing: Int)

class RoomDataExporter(
    private val db: HarbourDatabase,
    /** The live database file, context.getDatabasePath(HarbourDatabase.NAME). */
    private val databaseFile: File,
    /** Private folder shared through a FileProvider, e.g. cacheDir/exports. */
    private val exportDir: File,
    private val clock: Clock,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : DataExporter {

    /** Safe to call from the main thread: file and database work runs on [Dispatchers.IO]. */
    override suspend fun exportData(admin: User): ExportResult = withContext(Dispatchers.IO) {
        exportBlocking(admin)
    }

    private suspend fun exportBlocking(admin: User): ExportResult {
        require(admin.role == UserRole.Admin) { "Only an admin can export data" }
        val at = clock.instant()
        val stamp = FILE_STAMP.format(at.atZone(zone))

        if (!exportDir.isDirectory && !exportDir.mkdirs()) throw IOException("Cannot create $exportDir")
        exportDir.listFiles()?.forEach { it.delete() }

        val dbCopy = File(exportDir, "harbour-$stamp.db")
        val csv = File(exportDir, "harbour-items-$stamp.csv")

        val rows = db.itemDao().all()
        csv.writeText(ItemCsv.write(rows, zone), Charsets.UTF_8)
        copyDatabase(dbCopy)

        db.auditDao().insert(
            AuditLogEntity(
                sessionId = null,
                actorUserId = admin.id,
                eventType = "DATA_EXPORTED",
                details = jsonOf(
                    mapOf(
                        "files" to JSONArray(listOf(dbCopy.name, csv.name)),
                        "items" to rows.size,
                        "timezone" to zone.id,
                    ),
                ),
                createdAt = at.toEpochMilli(),
            ),
        )
        return ExportResult(dbCopy, csv, rows.size, at)
    }

    override suspend fun lastExportAt(): Instant? =
        db.auditDao().latest("DATA_EXPORTED")?.let { Instant.ofEpochMilli(it.createdAt) }

    override suspend fun itemSummary(): ItemSummary =
        db.itemDao().counts().let { ItemSummary(it.total, it.held, it.unverified, it.missing) }

    /**
     * Copies the database file inside a write transaction. The database uses a rollback journal (see
     * [HarbourDatabase.open]), so the file holds every committed change, and the transaction's lock
     * stops any write until the copy is done.
     */
    private suspend fun copyDatabase(target: File) {
        check(!File(databaseFile.path + "-wal").exists()) { "Export expects the rollback journal, not WAL" }
        db.withTransaction { databaseFile.copyTo(target, overwrite = true) }
    }

    private companion object {
        val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")
    }
}

/** The export's item list. UTF-8 with BOM and CRLF line ends, so Excel and Sheets open it cleanly. */
internal object ItemCsv {
    val HEADER = listOf("code", "name", "status", "holder", "since", "product_barcode", "item_id", "removed_at", "removed_reason")
    private val SINCE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private const val BOM = "﻿"

    fun write(rows: List<com.vertex.harbour.core.db.ItemWithHolder>, zone: ZoneId): String = buildString {
        append(BOM)
        appendRow(HEADER)
        rows.forEach { row ->
            val item = row.item
            appendRow(
                listOf(
                    item.code,
                    item.name,
                    item.status,
                    row.holderName.orEmpty(),
                    SINCE.format(Instant.ofEpochMilli(item.statusChangedAt).atZone(zone)),
                    item.productBarcode.orEmpty(),
                    item.id,
                    item.deletedAt?.let { SINCE.format(Instant.ofEpochMilli(it).atZone(zone)) }.orEmpty(),
                    listOfNotNull(item.deletedReason, item.deletedNote?.takeIf { it.isNotBlank() }).joinToString(": "),
                ),
            )
        }
    }

    private fun StringBuilder.appendRow(cells: List<String>) {
        cells.joinTo(this, ",") { cell(it) }
        append("\r\n")
    }

    /** Neutralises spreadsheet formulas, then quotes per RFC 4180 when needed. */
    fun cell(value: String): String {
        val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else {
            safe
        }
    }
}
