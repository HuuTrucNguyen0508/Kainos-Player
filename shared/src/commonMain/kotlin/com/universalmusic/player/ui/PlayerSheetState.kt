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
    val height: Float,
    private val open: MutableState<Boolean>,
    private val scope: CoroutineScope,
    private val tokens: SkinTokens,
) {
    private val drag = AnchoredDraggableState(open.value, DraggableAnchors {
        true at 0f
        false at height
    })
    private var settling: Job? = null
    var dragging = false
        private set
    var mini by mutableStateOf<Rect?>(null)
    val fraction get() = 1f - drag.requireOffset() / height
    val visible by derivedStateOf { open.value || fraction > 0f }

    fun move(delta: Float): Float {
        settling?.cancel()
        dragging = true
        return drag.dispatchRawDelta(delta)
    }

    fun release(velocity: Float, cancelled: Boolean = false) {
        if (!dragging) return
        // Project a short flick ahead so reversing near the midpoint changes the destination.
        val projected = drag.requireOffset() + velocity * .15f
        settle(if (cancelled) open.value else projected < height / 2f, velocity)
    }

    fun <T : Any> preview(back: PredictiveBackState<T>, target: T): PredictiveBackState<T>.Gesture {
        dragging = false
        settling?.cancel()
        val distance = height * fraction
        return back.start(
            target,
            onProgress = { drag.dispatchRawDelta(height - distance * (1f - it) - drag.requireOffset()) },
            onCancel = { settle(true, it * distance) },
            onCommit = { settle(false, it * distance) },
        )
    }

    fun settle(expanded: Boolean, velocity: Float = 0f) {
        dragging = false
        settling?.cancel()
        open.value = expanded
        val goal = if (expanded) 0f else height
        settling = scope.launch {
            tokens.settleGesture(drag.requireOffset(), goal, velocity) { offset ->
                drag.dispatchRawDelta(offset - drag.requireOffset())
            }
        }
    }

    fun dispose() {
        dragging = false
        settling?.cancel()
    }
}
