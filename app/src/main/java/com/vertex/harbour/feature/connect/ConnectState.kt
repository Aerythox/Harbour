package com.vertex.harbour.feature.connect

/**
 * Admin "Connection": where this phone sends its changes (phone-direct mode, user decision
 * 2026-12-10). The address and key are entered here, never built into the app. The saved key is
 * never shown again: changing the connection means entering both.
 */
data class ConnectState(
    val url: String = "",
    /** Only what the admin is typing now; masked on screen. */
    val token: String = "",
    val connected: Boolean = false,
    val lastSyncAt: Long? = null,
    /** Changes waiting to be sent. */
    val waiting: Int = 0,
    /** Why sync stopped, for admins (e.g. the phone was switched off). Null when fine. */
    val problem: String? = null,
    /** "Change address" was pressed: show the form while still connected to the old address. */
    val editing: Boolean = false,
    /** A connection test is running: disable the form. */
    val testing: Boolean = false,
    val error: String? = null,
) {
    val canConnect: Boolean get() = !testing && url.isNotBlank() && token.isNotBlank()

    /** Plain http (allowed until IT provides https, user 2026-12-10): the key isn't encrypted on the network. */
    val insecure: Boolean get() = url.trim().startsWith("http://", ignoreCase = true)
}

/** The disconnect confirmation is a dialog inside the screen; it calls [disconnect] when confirmed. */
interface ConnectActions {
    fun urlChange(text: String)
    fun tokenChange(text: String)
    /** Tests the address and key, then saves them and starts syncing. */
    fun connect()
    /**
     * Back to the form, prefilled with the saved address and an empty key. The old connection and
     * queued changes stay until a new address passes the test; [cancelChange] keeps the old one.
     */
    fun changeAddress()
    fun cancelChange()
    fun disconnect()
    fun syncNow()
    fun back()
}
