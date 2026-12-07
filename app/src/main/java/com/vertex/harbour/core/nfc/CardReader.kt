package com.vertex.harbour.core.nfc

import android.app.Activity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** UID of a tapped card as uppercase hex, e.g. "04A1B2C3". */
@JvmInline
value class CardUid(val value: String)

enum class NfcState { Unknown, Ready, Disabled, Unavailable }

/** Source of card taps. The real one uses the phone's NFC; tests can provide a fake. */
interface CardReader {
    val state: StateFlow<NfcState>
    val taps: Flow<CardUid>

    /** Call from the Activity's onResume. */
    fun start(activity: Activity)

    /** Call from the Activity's onPause. */
    fun stop(activity: Activity)
}