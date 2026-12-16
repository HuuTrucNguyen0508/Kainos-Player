package com.universalmusic.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

// Desktop uses Escape. Compose tests can supply a host for the two Android registrations.
internal interface BackHost {
    @Composable fun plain(enabled: Boolean, onBack: () -> Unit)
    @Composable fun predictive(enabled: Boolean, start: () -> PredictiveBackState<*>.Gesture)
}

internal val LocalBackHost = compositionLocalOf<BackHost?> { null }

@Composable
internal actual fun RegisterBackHandler(enabled: Boolean, onBack: () -> Unit) {
    LocalBackHost.current?.plain(enabled, onBack)
}

@Composable
internal actual fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    start: () -> PredictiveBackState<*>.Gesture,
) {
    LocalBackHost.current?.predictive(enabled, start)
}
