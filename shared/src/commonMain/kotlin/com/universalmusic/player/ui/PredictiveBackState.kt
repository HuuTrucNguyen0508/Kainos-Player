package com.universalmusic.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A gesture keeps the layer and callbacks that were on top when it began. Velocity is progress/s. */
internal class PredictiveBackState<T : Any> {
    var epoch = 0L
        private set
    var target by mutableStateOf<T?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    private var active: Gesture? = null

    /** A retired handler must not replace a newer gesture or interrupt its animation. */
    fun ignoredGesture() = Gesture(epoch, {}, {}, {})

    fun start(
        target: T,
        onProgress: (Float) -> Unit,
        onCancel: (Float) -> Unit,
        onCommit: (Float) -> Unit,
    ): Gesture {
        invalidate()
        this.target = target
        return Gesture(epoch, onProgress, onCancel, onCommit).also { active = it }
    }

    fun invalidate() {
        epoch++
        active = null
        target = null
        progress = 0f
    }

    inner class Gesture internal constructor(
        val epoch: Long,
        private val onProgress: (Float) -> Unit,
        private val onCancel: (Float) -> Unit,
        private val onCommit: (Float) -> Unit,
    ) {
        private var timeMs: Long? = null
        private var velocity = 0f

        fun update(value: Float, timeMillis: Long) {
            if (active !== this) return
            val previous = timeMs
            if (previous != null && timeMillis > previous) {
                velocity = (value - progress) * 1000f / (timeMillis - previous)
            }
            timeMs = timeMillis
            progress = value
            onProgress(value)
        }

        fun cancel() = finish(onCancel)
        fun commit() = finish(onCommit)

        private fun finish(callback: (Float) -> Unit) {
            if (active !== this) return
            invalidate()
            callback(velocity)
        }
    }
}
