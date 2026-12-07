package com.vertex.harbour.feature.export

import com.vertex.harbour.core.data.DataExporter
import com.vertex.harbour.core.data.ExportResult
import com.vertex.harbour.core.data.ItemSummary
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ExportState(
    /** False until lastExportAt has been read. */
    val loaded: Boolean = false,
    val lastExportAt: Instant? = null,
    /** Null until read (or if reading failed): the screen then leaves the counts out. */
    val summary: ItemSummary? = null,
    val preparing: Boolean = false,
    val error: String? = null,
)

class ExportController(
    private val admin: User,
    private val exporter: DataExporter,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ExportState())
    val state: StateFlow<ExportState> = _state.asStateFlow()

    private val _shares = Channel<ExportResult>(Channel.BUFFERED)

    /** Finished exports, for the screen to open the share sheet once each. */
    val shares: Flow<ExportResult> = _shares.receiveAsFlow()

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)

    init {
        this.scope.launch {
            val last = orNull { exporter.lastExportAt() }
            _state.value = _state.value.copy(loaded = true, lastExportAt = last)
        }
        refreshSummary()
    }

    /** The counts don't update by themselves: read on open and after each export. */
    private fun refreshSummary() {
        scope.launch {
            val summary = orNull { exporter.itemSummary() } ?: return@launch
            _state.value = _state.value.copy(summary = summary)
        }
    }

    private suspend fun <T> orNull(read: suspend () -> T): T? = try {
        read()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    fun export() {
        if (_state.value.preparing) return
        _state.value = _state.value.copy(preparing = true, error = null)
        scope.launch {
            val result = try {
                exporter.exportData(admin)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    preparing = false,
                    error = "Couldn't prepare the export. Nothing on the phone was changed. Try again.",
                )
                return@launch
            }
            _state.value = _state.value.copy(preparing = false, loaded = true, lastExportAt = result.at)
            refreshSummary()
            _shares.send(result)
        }
    }

    fun close() {
        job.cancel()
        scope.cancel()
    }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/**
 * Sue's copy: "Never exported", "Last export prepared: today at 15:02", "... yesterday at 09:10",
 * "... 3 Dec at 15:02". Local time, 24 h. "Prepared", not "shared": DATA_EXPORTED only proves the files were made.
 */
fun lastExportText(at: Instant?, now: Instant, zone: ZoneId): String {
    if (at == null) return "Never exported"
    val time = at.atZone(zone)
    val today = LocalDate.ofInstant(now, zone)
    val day = when (time.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> DAY_MONTH.format(time)
    }
    return "Last export prepared: $day at ${TIME.format(time)}"
}
