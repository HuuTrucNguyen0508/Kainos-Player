package com.universalmusic.player.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import com.universalmusic.player.ui.components.SkinPane
import com.universalmusic.player.ui.components.skinGround
import com.universalmusic.player.ui.theme.isTidelight
import com.universalmusic.player.ui.theme.LocalSkinTokens
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val LocalPlayerSheet = compositionLocalOf<PlayerSheetLayout?> { null }

internal class PlayerSheetLayout(val state: PlayerSheetState) {
    var root: LayoutCoordinates? = null
    private var art by mutableStateOf<Rect?>(null)
    var detailsReady by mutableStateOf(false)

    // The full-size painter stays in its scroll slot. Move its layer relative to the moving sheet.
    fun cover(): Rect? {
        val end = art ?: return null
        val start = state.mini ?: return end
        return lerp(start, end, state.fraction).translate(0f, -state.translation)
    }

    fun measureCover(slot: LayoutCoordinates) {
        root?.let { art = it.localBoundingBoxOf(slot, clipBounds = false) }
    }

    fun Modifier.liftCover() = graphicsLayer {
        val slot = art ?: return@graphicsLayer
        val cover = cover() ?: return@graphicsLayer
        if (slot.width > 0) {
            scaleX = cover.width / slot.width
            scaleY = scaleX
            translationX = cover.center.x - slot.center.x
            translationY = cover.center.y - slot.center.y
        }
    }
}

internal fun Modifier.slideBar(sheet: PlayerSheetState?) = if (sheet == null) this else onSizeChanged { sheet.bar.height = it.height }.drawWithContent {
    // Keep the pointer coordinate space and Scaffold's measured bottom inset fixed.
    translate(top = size.height * sheet.fraction) { this@drawWithContent.drawContent() }
}

internal class PlayerScroll(private val state: PlayerSheetState) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y >= 0 || state.fraction >= 1f) return Offset.Zero
        return Offset(0f, state.moveFromDetails(available.y))
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
        return Offset(0f, state.moveFromDetails(available.y))
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!state.dragging || state.fraction >= 1f) return Velocity.Zero
        state.release(available.y)
        return Velocity(0f, available.y)
    }
}

private fun Modifier.layerAccess(active: Boolean) = if (active) this else
    clearAndSetSemantics {}.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup()

private val PlayerSheetState.sheetAlpha get() = (fraction * 4f).coerceIn(0f, 1f)

@Composable
internal fun PlayerLayers(
    sheet: PlayerSheetState?,
    queueOpen: Boolean,
    player: @Composable () -> Unit,
    queue: @Composable () -> Unit,
    notice: @Composable BoxScope.() -> Unit,
    scaffold: @Composable (Modifier) -> Unit,
) {
    val ground = Modifier.skinGround()
    Box(if (sheet == null) Modifier.fillMaxSize() else ground.fillMaxSize()) {
        val background = if (sheet == null) ground else Modifier
            .layerAccess(!sheet.visible && !queueOpen)
            .drawWithContent {
                if (!queueOpen && sheet.fraction < 1f) {
                    if (!sheet.visible || sheet.sheetAlpha < 1f) drawContent()
                    else clipRect(bottom = sheet.translation) { this@drawWithContent.drawContent() }
                }
            }
            // Only the clip changes on each drag frame. Reuse the screen underneath it.
            .graphicsLayer()
        CompositionLocalProvider(LocalBackEnabled provides (sheet == null || (!sheet.handlesBack && !queueOpen))) {
            scaffold(background)
        }
        if (sheet == null) return@Box
        val focus = LocalFocusManager.current
        LaunchedEffect(sheet.visible, queueOpen) {
            if (sheet.visible || queueOpen) focus.clearFocus(force = true)
        }
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            PlayerSheet(sheet, !queueOpen, player)
            if (queueOpen) {
                SkinPane(Modifier.fillMaxSize().pointerInput(Unit) {}) {
                    Box(Modifier.fillMaxSize().queueInsets()) { queue() }
                }
            }
            val safeBottom = WindowInsets.safeDrawing.getBottom(LocalDensity.current)
            Box(
                Modifier.matchParentSize().offset {
                    val lift = if (queueOpen) 0f else (sheet.bar.height - safeBottom).coerceAtLeast(0) * (1f - sheet.fraction)
                    IntOffset(0, -lift.roundToInt())
                },
                content = notice,
            )
        }
    }
}

@Composable
private fun PlayerSheet(sheet: PlayerSheetState, top: Boolean, content: @Composable () -> Unit) {
    val layout = remember(sheet) { PlayerSheetLayout(sheet) }
    val scroll = remember(sheet) { PlayerScroll(sheet) }
    val opacity by remember(sheet) { derivedStateOf { sheet.sheetAlpha } }
    val fade = remember { Paint() }
    LaunchedEffect(layout, sheet.visible) {
        if (sheet.visible) withFrameNanos {}
        layout.detailsReady = sheet.visible
    }
    Box(
        Modifier.fillMaxSize()
            .layerAccess(top && sheet.visible)
            // Block taps behind the sheet and keep a stationary input target in its hit path.
            // Otherwise equal finger and sheet deltas look like duplicate local pointer events.
            .then(if (sheet.visible) Modifier.pointerInput(Unit) {} else Modifier)
            .graphicsLayer {
                translationY = sheet.translation
                alpha = if (top) 1f else 0f
            }
            .drawWithContent {
                val alpha = opacity
                if (alpha >= 1f) drawContent()
                else if (alpha > 0f) {
                    // Fade the group once, limiting the temporary surface to the visible strip.
                    val visible = Rect(0f, 0f, size.width, size.height - sheet.translation)
                    fade.alpha = alpha
                    clipRect(bottom = visible.bottom) {
                        drawContext.canvas.withSaveLayer(visible, fade) { this@drawWithContent.drawContent() }
                    }
                }
            }
            .graphicsLayer()
            .onGloballyPositioned { layout.root = it }
            .nestedScroll(scroll),
    ) {
        CompositionLocalProvider(LocalPlayerSheet provides layout) {
            SkinPane(Modifier.fillMaxSize(), content = content)
        }
    }
}

@Composable
internal fun Modifier.miniGestures(
    sheet: PlayerSheetState,
    buttons: () -> Rect?,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    edges: WindowInsets = WindowInsets.systemGestures,
): Modifier {
    val scope = rememberCoroutineScope()
    val tokens = LocalSkinTokens.current
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    val left = edges.getLeft(LocalDensity.current, LocalLayoutDirection.current)
    val right = edges.getRight(LocalDensity.current, LocalLayoutDirection.current)
    val width = LocalWindowInfo.current.containerSize.width
    var origin by remember { mutableStateOf(Offset.Zero) }
    var swipe by remember(sheet) { mutableFloatStateOf(0f) }
    var returning by remember(sheet) { mutableStateOf<Job?>(null) }
    return semantics {
        customActions = buildList {
            if (previous != null) add(CustomAccessibilityAction("Previous") { previous?.invoke(); true })
            if (next != null) add(CustomAccessibilityAction("Next") { next?.invoke(); true })
        }
    }.onGloballyPositioned { origin = it.positionInRoot() }
        .pointerInput(sheet, left, right, width) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val intent = sheet.intent
                val point = origin + down.position
                if (buttons()?.contains(point) == true) return@awaitEachGesture
                val excluded = point.x < left || point.x >= width - right
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var horizontal: Boolean? = null
                var released = false
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (change.isConsumed || change.id != down.id) break
                        if (sheet.intent != intent) {
                            change.consume()
                            break
                        }
                        val delta = change.position - down.position
                        if (horizontal == null && delta.getDistance() > viewConfiguration.touchSlop) {
                            horizontal = abs(delta.x) > abs(delta.y)
                            if (!excluded && horizontal) returning?.cancel()
                        }
                        if (horizontal == null) {
                            if (!change.pressed) break
                            continue
                        }
                        change.consume()
                        if (excluded) break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (horizontal) {
                            val enabled = if (delta.x < 0f) next != null else previous != null
                            swipe = if (enabled) delta.x else delta.x / 4f
                        } else {
                            sheet.move(change.position.y - change.previousPosition.y)
                        }
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    if (!excluded && horizontal != null) {
                        val velocity = tracker.calculateVelocity()
                        if (horizontal) {
                            val flick = swipe * velocity.x > 0 && abs(velocity.x) > size.width
                            if (released && (abs(swipe) > size.width / 4f || flick)) {
                                if (swipe < 0f) next?.invoke() else previous?.invoke()
                            }
                            returning = scope.launch { tokens.settleGesture(swipe, 0f, velocity.x) { swipe = it } }
                        } else {
                            sheet.release(velocity.y, cancelled = !released)
                        }
                    }
                }
            }
        }.graphicsLayer { alpha = 1f - sheet.fraction }
        .drawWithContent {
            translate(left = swipe) { this@drawWithContent.drawContent() }
        }
}

/** Tidelight's Queue pads itself, so its sky also fills the space behind the status bar. */
@Composable
internal fun Modifier.queueInsets() = if (isTidelight()) this else safeDrawingPadding()
