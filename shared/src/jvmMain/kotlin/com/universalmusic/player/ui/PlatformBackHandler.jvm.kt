package com.universalmusic.player.ui

import androidx.compose.runtime.Composable

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

@Composable
internal actual fun PlatformPredictiveBackHandler(
    enabled: Boolean,
    start: () -> PredictiveBackState<*>.Gesture,
) = Unit
