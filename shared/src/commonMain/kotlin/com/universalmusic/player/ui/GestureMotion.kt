package com.universalmusic.player.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.MotionDurationScale
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.SkinTokens
import kotlin.coroutines.coroutineContext

/** Use the skin's fast spatial duration as the time to reach about 98% of a critical step. */
internal suspend fun SkinTokens.settleGesture(
    from: Float,
    to: Float,
    velocity: Float?,
    bounce: Boolean = skin == Skin.CAELESTIA,
    move: (Float) -> Unit,
) {
    val duration = motion.fastSpatial.durationMs
    if (duration == 0 || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
        move(to)
        return
    }
    if (velocity == null) {
        val spec = motion.spatial
        animate(from, to, animationSpec = tween(spec.durationMs, easing = spec.easing)) { value, _ -> move(value) }
        return
    }
    val frequency = 5800f / duration
    val damping = if (bounce) Spring.DampingRatioLowBouncy else Spring.DampingRatioNoBouncy
    animate(from, to, velocity, spring(damping, frequency * frequency)) { value, _ -> move(value) }
}
