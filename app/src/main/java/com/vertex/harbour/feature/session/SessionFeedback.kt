package com.vertex.harbour.feature.session

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember

/**
 * Haptics and short tones for session feedback (Sue's spec). Tones use the notification stream,
 * so they follow the phone's volume and can be muted with the volume buttons.
 */
class SessionFeedback(private val tones: ToneGenerator?) {

    fun added(view: View) {
        view.performHapticFeedback(confirmHaptic())
        beep(ToneGenerator.TONE_PROP_BEEP)
    }

    fun rejected(view: View) {
        view.performHapticFeedback(rejectHaptic())
        beep(ToneGenerator.TONE_PROP_NACK)
    }

    fun confirmed(view: View) {
        view.performHapticFeedback(confirmHaptic())
        beep(ToneGenerator.TONE_PROP_ACK)
    }

    /** Timer warnings: haptic only, no sound. */
    fun timerWarning(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun beep(tone: Int) {
        try {
            tones?.startTone(tone, TONE_MILLIS)
        } catch (_: RuntimeException) {
            // Some devices refuse tones; feedback still has haptics and visuals.
        }
    }

    private fun confirmHaptic() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.VIRTUAL_KEY

    private fun rejectHaptic() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
        else HapticFeedbackConstants.LONG_PRESS

    fun release() {
        tones?.release()
    }

    companion object {
        private const val TONE_MILLIS = 150
        private const val TONE_VOLUME = 80

        fun create(): SessionFeedback {
            val tones = try {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, TONE_VOLUME)
            } catch (_: RuntimeException) {
                null
            }
            return SessionFeedback(tones)
        }
    }
}

@Composable
fun rememberSessionFeedback(): SessionFeedback {
    val feedback = remember { SessionFeedback.create() }
    DisposableEffect(feedback) { onDispose { feedback.release() } }
    return feedback
}
