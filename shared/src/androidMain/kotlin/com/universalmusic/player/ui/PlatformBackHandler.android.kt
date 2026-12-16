package com.universalmusic.player.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.Composable

@Composable
internal actual fun RegisterBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}

@Composable
internal actual fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    start: () -> PredictiveBackState<*>.Gesture,
) {
    // AndroidX also delivers button Back and pre-34 Back as an empty flow.
    PredictiveBackHandler(enabled = enabled) { events ->
        val gesture = start()
        try {
            events.collect { event ->
                gesture.update(event.progress, event.frameTimeMillis.takeIf { it > 0 } ?: SystemClock.uptimeMillis())
            }
            gesture.commit()
        } catch (cancelled: CancellationException) {
            gesture.cancel()
            throw cancelled
        }
    }
}
