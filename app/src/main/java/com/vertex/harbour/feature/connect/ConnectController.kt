package com.vertex.harbour.feature.connect

import com.vertex.harbour.core.security.DirectusConnection
import com.vertex.harbour.core.sync.SyncStatus
import com.vertex.harbour.core.sync.direct.ConnectionCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What the Connection screen needs from sync; the app passes [com.vertex.harbour.core.sync.SyncService]. */
interface ConnectionPort {
    val status: StateFlow<SyncStatus>
    val connected: StateFlow<Boolean>
    val pending: Flow<Int>
    fun savedUrl(): String?
    suspend fun check(connection: DirectusConnection): ConnectionCheck
    fun connect(connection: DirectusConnection)
    fun disconnect()
    fun syncNow()
}

class ConnectController(
    private val port: ConnectionPort,
    private val scope: CoroutineScope,
    private val onBack: () -> Unit,
) : ConnectActions {
    private val _state = MutableStateFlow(ConnectState(url = port.savedUrl().orEmpty(), connected = port.connected.value))
    val state: StateFlow<ConnectState> = _state.asStateFlow()
    private var testJob: Job? = null
    private val watch: Job = scope.launch {
        combine(port.status, port.connected, port.pending) { status, connected, pending -> Triple(status, connected, pending) }
            .collect { (status, connected, pending) ->
                _state.value = _state.value.copy(
                    connected = connected,
                    lastSyncAt = status.lastSyncAt,
                    waiting = pending,
                    problem = if (connected) status.needsAdmin ?: status.unreachable else null,
                )
            }
    }

    override fun urlChange(text: String) {
        if (!_state.value.testing) _state.value = _state.value.copy(url = text, error = null)
    }

    override fun tokenChange(text: String) {
        if (!_state.value.testing) _state.value = _state.value.copy(token = text, error = null)
    }

    override fun connect() {
        val s = _state.value
        if (!s.canConnect) return
        val connection = DirectusConnection(s.url.trim().trimEnd('/'), s.token.trim())
        _state.value = s.copy(testing = true, error = null)
        testJob = scope.launch {
            val check = try {
                port.check(connection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ConnectionCheck.UNREACHABLE
            }
            if (check == ConnectionCheck.OK) {
                port.connect(connection)
                // The key is saved now; never keep it on screen.
                _state.value = _state.value.copy(testing = false, editing = false, token = "", url = connection.baseUrl, error = null)
            } else {
                _state.value = _state.value.copy(testing = false, error = messageFor(check))
            }
        }
    }

    override fun changeAddress() {
        val s = _state.value
        if (!s.connected || s.testing) return
        _state.value = s.copy(editing = true, url = port.savedUrl().orEmpty(), token = "", error = null)
    }

    override fun cancelChange() {
        testJob?.cancel()
        _state.value = _state.value.copy(editing = false, testing = false, token = "", url = port.savedUrl().orEmpty(), error = null)
    }

    override fun disconnect() {
        testJob?.cancel()
        port.disconnect()
        _state.value = _state.value.copy(token = "", testing = false, error = null)
    }

    override fun syncNow() {
        if (port.connected.value) port.syncNow()
    }

    override fun back() {
        testJob?.cancel()
        watch.cancel()
        onBack()
    }

    companion object {
        fun messageFor(check: ConnectionCheck): String? = when (check) {
            ConnectionCheck.OK -> null
            ConnectionCheck.BAD_ADDRESS -> "That address doesn't look right. It should start with https:// or http://."
            ConnectionCheck.UNKNOWN_HOST -> "Can't find the server address. Use the server's IP address instead of its name, or join the network the server is on."
            ConnectionCheck.UNREACHABLE -> "Can't reach that address."
            ConnectionCheck.HTTP_BLOCKED -> "This phone only connects to secure (https) addresses."
            ConnectionCheck.REFUSED -> "That key wasn't accepted."
            ConnectionCheck.NOT_SET_UP -> "This phone isn't set up in Harbour's database yet. Ask whoever manages Harbour."
        }
    }
}
