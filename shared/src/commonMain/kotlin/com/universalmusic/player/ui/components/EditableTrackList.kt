package com.universalmusic.player.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import com.universalmusic.player.ui.settleGesture
import com.universalmusic.player.ui.theme.LocalSkinTokens
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal val EditTarget = 48.dp

private class Pickup(
    val id: String,
    val ids: List<String>,
    val positions: Map<String, Int>,
    val grab: Float,
    y: Float,
) {
    val from = positions.getValue(id)
    var slot by mutableIntStateOf(from)
    var finger by mutableFloatStateOf(y)
    val top get() = finger - grab
}

private class Drop(drag: Pickup, val velocity: Float, changed: Boolean) {
    val id = drag.id
    val top = drag.top
    var pending by mutableStateOf(drag.takeIf { changed })
    var offset by mutableStateOf<Float?>(null)
}

/** The list owns the pointer stream so replacing or recycling a lazy row cannot end a drag. */
internal class EditableTrackList(
    private val list: LazyListState,
    private val feedback: HapticFeedback,
) {
    private var pickup by mutableStateOf<Pickup?>(null)
    private var drop by mutableStateOf<Drop?>(null)
    private var pressedHandle: Pair<PointerId, String>? = null

    fun previewIndex(slot: Int, ids: List<String>): Int {
        val drag = pickup ?: drop?.pending ?: return slot
        if (ids != drag.ids) return slot
        return when {
            slot == drag.slot -> drag.from
            slot in drag.from until drag.slot -> slot + 1
            slot in (drag.slot + 1)..drag.from -> slot - 1
            else -> slot
        }
    }

    @Composable
    fun Handle(id: String, title: String) {
        val target = Modifier.size(EditTarget).then(handle(id)).semantics {
            contentDescription = "Drag to reorder $title"
        }
        Box(target, Alignment.Center) { Icon(Icons.Default.DragHandle, null) }
    }

    // The child consumes down before the row can play. The list reads the ID on the same Main pass.
    private fun handle(id: String) = Modifier.pointerInput(this@EditableTrackList, id) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            pressedHandle = down.id to id
            down.consume()
            // The list may already be waiting for another finger to lift.
            try {
                awaitPointerEvent(PointerEventPass.Final)
            } finally {
                pressedHandle = null
            }
        }
    }

    private fun offset(id: String) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset?.toFloat()

    private fun crossMidpoints(drag: Pickup, direction: Float) {
        if (direction == 0f) return
        var target = drag.slot
        for (row in list.layoutInfo.visibleItemsInfo) {
            val index = drag.positions[row.key] ?: continue
            if (index == drag.from) continue
            val midpoint = row.offset + row.size / 2f
            val slot = when {
                index in drag.from + 1..drag.slot -> index - 1
                index in drag.slot until drag.from -> index + 1
                else -> index
            }
            if (direction > 0 && slot > target && drag.finger >= midpoint) target = slot
            if (direction < 0 && slot < target && drag.finger <= midpoint) target = slot
        }
        if (target == drag.slot) return
        // LazyColumn normally follows its first visible key when the data moves.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        repeat(abs(target - drag.slot)) { feedback.performHapticFeedback(HapticFeedbackType.SegmentTick) }
        drag.slot = target
    }

    @Composable
    fun gestures(ids: List<String>, onDrop: (Int, Int) -> Unit): Modifier {
        val commit by rememberUpdatedState(onDrop)
        val positions = remember(ids) { ids.withIndex().associate { it.value to it.index } }
        val tokens = LocalSkinTokens.current
        val edge = with(LocalDensity.current) { EditTarget.toPx() }
        LaunchedEffect(pickup) {
            val drag = pickup ?: return@LaunchedEffect
            fun edgeDepth(): Float {
                val bottom = list.layoutInfo.viewportEndOffset
                return when {
                    drag.finger < edge && list.canScrollBackward -> drag.finger - edge
                    drag.finger > bottom - edge && list.canScrollForward -> drag.finger - bottom + edge
                    else -> 0f
                }.coerceIn(-edge, edge)
            }
            snapshotFlow { edgeDepth() != 0f }.collectLatest { scrolling ->
                if (!scrolling) return@collectLatest
                var previous = withFrameNanos { it }
                while (pickup === drag) {
                    val now = withFrameNanos { it }
                    if (pickup !== drag) break
                    val seconds = ((now - previous) / 1e9f).coerceAtMost(.05f)
                    previous = now
                    val consumed = list.scrollBy(edgeDepth() * 12f * seconds)
                    if (pickup === drag) crossMidpoints(drag, consumed)
                }
            }
        }
        val currentIds by rememberUpdatedState(ids)
        LaunchedEffect(drop) {
            val released = drop ?: return@LaunchedEffect
            released.pending?.let { drag ->
                // Keep the preview while a posted session edit catches up. A rejected edit
                // publishes nothing, so bound the wait and settle back to the original slot.
                if (currentIds == drag.ids) {
                    val firstFrame = withFrameNanos { it }
                    while (currentIds == drag.ids) {
                        if (withFrameNanos { it } - firstFrame >= 250_000_000L) break
                    }
                }
                released.pending = null
            }
            // The final order can add or remove a section header. Settle from the new layout.
            withFrameNanos { }
            val start = released.top - (offset(released.id) ?: released.top)
            tokens.settleGesture(start, 0f, released.velocity, bounce = false) { released.offset = it }
            drop = null
        }
        return Modifier.pointerInput(this, ids) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pressed = pressedHandle
                pressedHandle = null
                if (pressed == null || pressed.first != down.id) return@awaitEachGesture
                val id = pressed.second
                val top = offset(id) ?: return@awaitEachGesture
                val drag = Pickup(id, ids, positions, down.position.y - top, down.position.y)
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                drop = null
                pickup = drag
                feedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                var released = false
                try {
                    while (true) {
                        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                        if (changes.size != 1) {
                            changes.forEach { it.consume() }
                            break
                        }
                        val change = changes.single()
                        if (change.id != down.id || change.isConsumed) break
                        change.consume()
                        velocity.addPosition(change.uptimeMillis, change.position)
                        val delta = change.position.y - drag.finger
                        drag.finger = change.position.y
                        crossMidpoints(drag, delta)
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    pickup = null
                    val changed = released && drag.from != drag.slot
                    drop = Drop(drag, velocity.calculateVelocity().y, changed)
                    if (changed) commit(drag.from, drag.slot)
                }
            }
        }
    }

    @Composable
    fun placement(scope: LazyItemScope, id: String): Modifier {
        val held = pickup?.takeIf { it.id == id }
        val released = drop?.takeIf { it.id == id }
        if (held != null || released != null) {
            return Modifier.zIndex(1f).graphicsLayer {
                val top = held?.top ?: requireNotNull(released).top
                translationY = released?.offset ?: (top - (offset(id) ?: top))
            }.background(MaterialTheme.colorScheme.surfaceContainerHigh)
        }
        val duration = LocalSkinTokens.current.motion.fastSpatial.durationMs
        if (duration == 0) return Modifier
        val frequency = 5800f / duration
        return with(scope) {
            Modifier.animateItem(
                fadeInSpec = null, fadeOutSpec = null,
                placementSpec = spring(Spring.DampingRatioNoBouncy, frequency * frequency),
            )
        }
    }
}

@Composable
internal fun rememberEditableTrackList(list: LazyListState, itemCount: Int): EditableTrackList {
    val feedback = LocalHapticFeedback.current
    // Lazy keys are evaluated before pointer cancellation. Never preview old slots in a shorter list.
    return remember(list, feedback, itemCount) { EditableTrackList(list, feedback) }
}

@Composable
internal fun SwipeToRemove(
    ids: List<String>,
    onRemove: (() -> Unit)?,
    content: @Composable (controls: Modifier) -> Unit,
) {
    val remove by rememberUpdatedState(onRemove)
    val tokens = LocalSkinTokens.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val sign = if (direction == LayoutDirection.Ltr) -1 else 1
    val edges = WindowInsets.systemGestures
    val left = edges.getLeft(density, direction)
    val right = LocalWindowInfo.current.containerSize.width - edges.getRight(density, direction)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var controls by remember { mutableStateOf(Rect.Zero) }
    var shift by remember { mutableFloatStateOf(0f) }
    val revealing by remember { derivedStateOf { shift != 0f } }
    var settling by remember { mutableStateOf<Job?>(null) }
    var dismissing by remember { mutableStateOf(false) }
    val swipe = Modifier.pointerInput(ids, onRemove != null, left, right, sign) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (dismissing) {
                down.consume()
                return@awaitEachGesture
            }
            val point = origin + down.position
            if (remove == null || down.type == PointerType.Mouse || controls.contains(point) ||
                point.x < left || point.x >= right
            ) return@awaitEachGesture
            val velocity = VelocityTracker()
            velocity.addPosition(down.uptimeMillis, down.position)
            var locked = false
            var released = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (!locked) {
                        val elapsed = change.uptimeMillis - down.uptimeMillis
                        if (!change.pressed || elapsed >= viewConfiguration.longPressTimeoutMillis) break
                        if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                        if (delta.x * sign <= abs(delta.y)) break
                        locked = true
                        settling?.cancel()
                    }
                    change.consume()
                    velocity.addPosition(change.uptimeMillis, change.position)
                    shift = (delta.x * sign).coerceIn(0f, size.width.toFloat()) * sign
                    if (!change.pressed) {
                        released = true
                        break
                    }
                }
            } finally {
                if (locked) {
                    val speed = velocity.calculateVelocity().x
                    val exit = size.width.toFloat() * sign
                    val commit = released && abs(shift) > size.width / 2f
                    if (commit) {
                        dismissing = true
                        remove?.invoke()
                    }
                    settling = scope.launch {
                        if (commit) {
                            // A posted edit can arrive after release. Keep moving out until the
                            // keyed row disappears. If the edit was rejected, restore the row.
                            tokens.settleGesture(shift, exit, speed.takeIf { it * sign > 0f } ?: 0f, bounce = false) {
                                shift = it.coerceIn(-abs(exit), abs(exit))
                            }
                            delay(250)
                            dismissing = false
                        }
                        tokens.settleGesture(shift, 0f, if (commit) 0f else speed, bounce = false) { shift = it }
                    }
                }
            }
        }
    }
    Box(Modifier.clipToBounds().onGloballyPositioned { origin = it.positionInWindow() }.then(swipe)) {
        if (revealing) {
            Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.error), Alignment.CenterEnd) {
                Text("Remove", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onError)
            }
        }
        Box(Modifier.graphicsLayer { translationX = shift }.then(
            if (!revealing) Modifier else Modifier.background(MaterialTheme.colorScheme.surface),
        )) {
            content(Modifier.onGloballyPositioned {
                controls = Rect(it.positionInWindow(), it.size.toSize())
            })
        }
    }
}
