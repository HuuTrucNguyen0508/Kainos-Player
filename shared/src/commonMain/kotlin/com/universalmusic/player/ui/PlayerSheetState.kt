package com.universalmusic.player.ui

import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import com.universalmusic.player.ui.theme.SkinTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun playerLayoutBand(width: Dp, android: Boolean) =
    if (android && width < DesktopWideMinWidth) DesktopLayoutBand.Narrow else desktopLayoutBand(width)

internal class PlayerBarMeasurements {
    var cover by mutableStateOf<Rect?>(null)
    var height by mutableIntStateOf(0)
}

/** Offsets and velocities are positive downwards. Only a committed destination survives resize. */
internal class PlayerSheetState(
    private val height: Float,
    private val open: MutableState<Boolean>,
    private val scope: CoroutineScope,
    private val tokens: SkinTokens,
    private val back: PredictiveBackState<String>,
    private val safeTop: Int = 0,
    val bar: PlayerBarMeasurements = PlayerBarMeasurements(),
    val shortWindow: Boolean = false,
) {
    private fun anchors(travel: Float) = DraggableAnchors {
        true at 0f
        false at travel
    }
    private fun distance(cover: Rect?) = cover?.top?.minus(safeTop)?.takeIf { it > 0f } ?: height
    private val drag = AnchoredDraggableState(open.value, anchors(distance(bar.cover)))
    private val travel get() = drag.anchors.positionOf(false)
    private var settling by mutableStateOf<Job?>(null)
    var intent = 0L
        private set
    val handlesBack get() = open.value || dragging
    var dragging by mutableStateOf(false)
        private set
    var mini: Rect?
        get() = bar.cover
        set(value) {
            bar.cover = value
            val distance = distance(value)
            if (travel == distance) return
            val progress = fraction
            drag.updateAnchors(anchors(distance), open.value)
            drag.dispatchRawDelta(distance * (1f - progress) - drag.requireOffset())
        }
    val fraction get() = 1f - drag.requireOffset() / travel
    val translation get() = if (visible) drag.requireOffset() else height
    val visible by derivedStateOf { open.value || settling != null || fraction > 0f }

    fun move(delta: Float): Float {
        if (!dragging) back.invalidate()
        settling?.cancel()
        settling = null
        dragging = true
        return drag.dispatchRawDelta(delta)
    }

    fun moveFromDetails(delta: Float): Float {
        val consumed = move(delta)
        if (fraction == 1f) dragging = false
        return consumed
    }

    fun release(velocity: Float, cancelled: Boolean = false) {
        if (!dragging) return
        // Project a short flick ahead so reversing near the midpoint changes the destination.
        val projected = drag.requireOffset() + velocity * .15f
        settle(if (cancelled) open.value else projected < travel / 2f, velocity)
    }

    fun preview(): PredictiveBackState<String>.Gesture {
        intent++
        dragging = false
        settling?.cancel()
        settling = null
        val start = fraction
        return back.start(
            "player",
            onProgress = { drag.dispatchRawDelta(travel * (1f - start * (1f - it)) - drag.requireOffset()) },
            onCancel = { settle(true, it * start * travel) },
            onCommit = { settle(false, it * start * travel) },
        )
    }

    fun settle(expanded: Boolean, velocity: Float? = null) {
        back.invalidate()
        intent++
        dragging = false
        settling?.cancel()
        settling = null
        open.value = expanded
        val goal = drag.anchors.positionOf(expanded)
        val from = drag.requireOffset()
        if (goal == from) return
        // Keep the original spring clock and scale its trajectory to the latest measurement.
        val distance = travel
        settling = scope.launch(start = CoroutineStart.LAZY) {
            tokens.settleGesture(from, goal, velocity, bounce = false) { offset ->
                drag.dispatchRawDelta(offset / distance * travel - drag.requireOffset())
            }
            settling = null
        }
        settling?.start()
    }

    fun dispose() {
        back.invalidate()
        intent++
        dragging = false
        settling?.cancel()
        settling = null
    }
}
