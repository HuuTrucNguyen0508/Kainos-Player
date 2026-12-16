package com.universalmusic.player.ui

import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import com.universalmusic.player.ui.theme.SkinTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun playerLayoutBand(width: Dp, android: Boolean) =
    if (android && width < DesktopWideMinWidth) DesktopLayoutBand.Narrow else desktopLayoutBand(width)

/** Offsets and velocities are positive downwards. Only a committed destination survives resize. */
internal class PlayerSheetState(
    private val height: Float,
    private val open: MutableState<Boolean>,
    private val scope: CoroutineScope,
    private val tokens: SkinTokens,
    private val safeTop: Int = 0,
    private val invalidateBack: () -> Unit = {},
) {
    private fun anchors(travel: Float) = DraggableAnchors {
        true at 0f
        false at travel
    }
    private val drag = AnchoredDraggableState(open.value, anchors(height))
    private val travel get() = drag.anchors.positionOf(false)
    private var settling: Job? = null
    var intent = 0L
        private set
    var dragging = false
        private set
    private var cover by mutableStateOf<Rect?>(null)
    var mini: Rect?
        get() = cover
        set(value) {
            cover = value
            val distance = value?.top?.minus(safeTop)?.takeIf { it > 0f } ?: height
            if (travel == distance) return
            val progress = fraction
            drag.updateAnchors(anchors(distance), open.value)
            if (dragging || settling?.isActive == true) {
                drag.dispatchRawDelta(distance * (1f - progress) - drag.requireOffset())
                if (!dragging) settle(open.value)
            }
        }
    val fraction get() = 1f - drag.requireOffset() / travel
    val translation get() = if (fraction == 0f) height else drag.requireOffset()
    val visible by derivedStateOf { open.value || fraction > 0f }

    fun move(delta: Float): Float {
        if (!dragging) invalidateBack()
        settling?.cancel()
        dragging = true
        return drag.dispatchRawDelta(delta)
    }

    fun release(velocity: Float, cancelled: Boolean = false) {
        if (!dragging) return
        // Project a short flick ahead so reversing near the midpoint changes the destination.
        val projected = drag.requireOffset() + velocity * .15f
        settle(if (cancelled) open.value else projected < travel / 2f, velocity)
    }

    fun <T : Any> preview(back: PredictiveBackState<T>, target: T): PredictiveBackState<T>.Gesture {
        intent++
        dragging = false
        settling?.cancel()
        val distance = travel * fraction
        return back.start(
            target,
            onProgress = { drag.dispatchRawDelta(travel - distance * (1f - it) - drag.requireOffset()) },
            onCancel = { settle(true, it * distance) },
            onCommit = { settle(false, it * distance) },
        )
    }

    fun settle(expanded: Boolean, velocity: Float? = null) {
        intent++
        dragging = false
        settling?.cancel()
        open.value = expanded
        val goal = drag.anchors.positionOf(expanded)
        if (goal == drag.requireOffset() && (velocity == null || velocity == 0f)) return
        settling = scope.launch {
            tokens.settleGesture(drag.requireOffset(), goal, velocity) { offset ->
                drag.dispatchRawDelta(offset - drag.requireOffset())
            }
        }
    }

    fun dispose() {
        intent++
        dragging = false
        settling?.cancel()
    }
}
