package com.vertex.harbour.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay

/**
 * Calls [onTimeout] after [timeoutMillis] with no touch on [content]. Any touch restarts the
 * countdown. Used on admin screens so they never sit open for whoever walks up next.
 */
@Composable
fun IdleTimeout(
    timeoutMillis: Long,
    onTimeout: () -> Unit,
    /** Also restarts the countdown when it changes, e.g. text typed on the keyboard (not a touch here). */
    activity: Any? = null,
    content: @Composable () -> Unit,
) {
    val currentOnTimeout by rememberUpdatedState(onTimeout)
    var touches by remember { mutableLongStateOf(0L) }

    LaunchedEffect(touches, activity) {
        delay(timeoutMillis)
        currentOnTimeout()
    }

    Box(
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Initial pass: see the touch before buttons consume it.
                    awaitPointerEvent(PointerEventPass.Initial)
                    touches++
                }
            }
        },
    ) {
        content()
    }
}
