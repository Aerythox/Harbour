package com.vertex.harbour.core.nfc

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidCardReader(context: Context) : CardReader {

    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(context)

    private val _state = MutableStateFlow(currentState())
    override val state: StateFlow<NfcState> = _state.asStateFlow()

    private val _taps = MutableSharedFlow<CardUid>(extraBufferCapacity = 8)
    override val taps: SharedFlow<CardUid> = _taps.asSharedFlow()

    override fun start(activity: Activity) {
        _state.value = currentState()
        val nfc = adapter?.takeIf { it.isEnabled } ?: return
        nfc.enableReaderMode(
            activity,
            { tag -> _taps.tryEmit(CardUid(tag.id.toHex())) },
            READER_FLAGS,
            null,
        )
    }

    override fun stop(activity: Activity) {
        adapter?.disableReaderMode(activity)
    }

    private fun currentState(): NfcState = when {
        adapter == null -> NfcState.Unavailable
        !adapter.isEnabled -> NfcState.Disabled
        else -> NfcState.Ready
    }

    private companion object {
        const val READER_FLAGS =
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                    NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
    }
}

private fun ByteArray.toHex() = joinToString("") { "%02X".format(it) }