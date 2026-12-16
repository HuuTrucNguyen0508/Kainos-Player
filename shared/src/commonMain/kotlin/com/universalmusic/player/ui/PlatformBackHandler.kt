package com.universalmusic.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

/** Platform back: Android system/gesture back; desktop no-op (Escape uses [UiRequest.DISMISS_OVERLAY]). */
@Composable
fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    RegisterBackHandler(enabled && LocalBackEnabled.current, onBack)
}

internal val LocalBackEnabled = compositionLocalOf { true }

@Composable
internal expect fun RegisterBackHandler(enabled: Boolean, onBack: () -> Unit)

@Composable
internal expect fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    start: () -> PredictiveBackState<*>.Gesture,
)
