package com.universalmusic.player.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import com.universalmusic.player.ui.navigation.AppDestination
import com.universalmusic.player.ui.screens.CollectionPage
import com.universalmusic.player.ui.screens.CollectionStack
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.MotionSpec
import com.universalmusic.player.ui.theme.SkinTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal fun pageKey(tab: String, page: CollectionPage) = "$tab:${page.id}"

internal data class PageRoute(
    val tab: AppDestination,
    val stack: CollectionStack,
    val pages: List<CollectionPage> = stack.stack.value,
) {
    val page get() = pages.lastOrNull()
    val key = page?.let(::keyFor) ?: tab.name
    fun keyFor(page: CollectionPage) = pageKey(tab.name, page)
}

private data class PageMove(val lower: PageRoute, val upper: PageRoute) {
    fun sameLayers(other: PageMove?) = lower == other?.lower && upper == other.upper
    val tabChange = lower.tab != upper.tab
}

/** One fraction per foreground layer. Back takes over at the exact position of an interrupted push. */
internal class NavigationMotion(
    private val back: PredictiveBackState<String>,
    private val scope: CoroutineScope,
    private val tokens: SkinTokens,
    initial: PageRoute,
    queueOpen: Boolean,
) {
    private inner class Slide(open: Boolean) {
        var position by mutableFloatStateOf(if (open) 1f else 0f)
        var opacity by mutableFloatStateOf(position)
        private var job: Job? = null

        fun stop() {
            job?.cancel()
            job = null
        }

        fun snap(value: Float, alpha: Float = value) {
            position = value
            opacity = alpha
        }

        fun settle(goal: Float, spec: MotionSpec, velocity: Float? = null, done: () -> Unit = {}) {
            stop()
            if (scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f || spec.durationMs == 0) {
                snap(goal)
                done()
                return
            }
            job = scope.launch {
                if (velocity != null) {
                    val start = position
                    val alpha = opacity
                    tokens.settleGesture(start, goal, velocity, bounce = false) {
                        val value = it.coerceIn(0f, 1f)
                        val fraction = if (start == goal) 1f else ((value - start) / (goal - start)).coerceIn(0f, 1f)
                        snap(value, alpha + (goal - alpha) * fraction)
                    }
                } else coroutineScope {
                    val fade = tokens.motion.effects
                    if (this@Slide === page) launch {
                        animate(opacity, goal, animationSpec = tween(fade.durationMs, easing = fade.easing)) { v, _ ->
                            opacity = v
                        }
                    }
                    animate(position, goal, animationSpec = tween(spec.durationMs, easing = spec.easing)) { v, _ ->
                        position = v.coerceIn(0f, 1f)
                    }
                }
                done()
            }
        }
    }

    private val queue = Slide(queueOpen)
    private val page = Slide(true)
    // Retain at most the other list root during Home ↔ Library round trips.
    // Pages, Search and Settings must release their focus, dialogs and camera.
    private var previousRoot by mutableStateOf<PageRoute?>(null)
    private var move by mutableStateOf<PageMove?>(null)
    var current by mutableStateOf(initial)
        private set
    private var queueShown = queueOpen
    var queueVisible by mutableStateOf(queueOpen)
        private set
    val queuePosition get() = queue.position
    val settled get() = move == null && !queueVisible
    private var previewing: String? = null

    fun sync(route: PageRoute, open: Boolean, target: String?) {
        if (previewing != target) invalidate()
        show(route.copy(pages = route.stack.stack.value))
        showQueue(open)
    }

    fun showQueue(open: Boolean, velocity: Float? = null) {
        if (queueShown == open) return
        invalidate()
        queueShown = open
        queueVisible = true
        queue.settle(if (open) 1f else 0f, tokens.motion.fastSpatial, velocity) { queueVisible = open }
    }

    fun show(route: PageRoute, velocity: Float? = null) {
        if (route == current) return
        invalidate()
        val previous = current
        previousRoot = previous.takeIf {
            previous.page == null && route.page == null &&
                ((previous.tab == AppDestination.Home && route.tab == AppDestination.Library) ||
                    (previous.tab == AppDestination.Library && route.tab == AppDestination.Home))
        }
        current = route
        val pop = route.tab == previous.tab && route.pages.size < previous.pages.size
        val next = if (pop) PageMove(route, previous) else PageMove(previous, route)
        if (!next.sameLayers(move)) {
            page.snap(if (pop) 1f else 0f)
            move = next
        }
        val spec = if (next.tabChange) tokens.motion.effects else tokens.motion.standard
        page.settle(if (pop) 0f else 1f, spec, velocity) { move = null }
    }

    fun previewQueue(close: () -> Unit): PredictiveBackState<String>.Gesture {
        // A second Back can arrive before the previous handler leaves composition.
        if (!queueShown) return back.ignoredGesture()
        return preview("queue", queue) { velocity ->
            showQueue(false, velocity)
            close()
        }
    }

    fun previewPage(onBack: () -> Unit = {}): PredictiveBackState<String>.Gesture {
        val origin = current
        if (origin.page == null) return back.start(origin.key, {}, {}, { onBack() })
        val stack = origin.stack
        val exit = PageMove(origin.copy(pages = origin.pages.dropLast(1)), origin)
        if (!exit.sameLayers(move)) page.snap(1f)
        move = exit
        return preview(origin.key, page) { velocity ->
            if (current == origin && stack.top === origin.page) {
                show(exit.lower, velocity)
                stack.back()
            } else {
                page.snap(1f)
                move = null
            }
        }
    }

    private fun preview(target: String, slide: Slide, commit: (Float?) -> Unit): PredictiveBackState<String>.Gesture {
        slide.stop()
        previewing = target
        val start = slide.position
        val alpha = slide.opacity
        var progressed = false
        return back.start(
            target,
            onProgress = {
                progressed = true
                slide.snap(start * (1f - it), alpha * (1f - it))
            },
            onCancel = {
                previewing = null
                val spec = if (slide === queue) tokens.motion.fastSpatial else tokens.motion.standard
                slide.settle(1f, spec, -it * start) { if (slide === page) move = null }
            },
            onCommit = {
                previewing = null
                commit(if (progressed) -it * start else null)
            },
        )
    }

    /** Sheet intents invalidate the shared gesture even when the underlying page doesn't change. */
    fun invalidate() {
        val target = previewing ?: return
        if (back.target == target) back.invalidate()
        previewing = null
        if (target == "queue") queue.snap(1f) else {
            page.snap(1f)
            move = null
        }
    }

    fun dispose() {
        invalidate()
        queue.stop()
        page.stop()
    }

    @Composable
    fun Pages(content: @Composable (PageRoute, Boolean) -> Unit) {
        val transition = move?.takeUnless { it.lower.key == it.upper.key }
        val focus = LocalFocusManager.current
        val direction = LocalLayoutDirection.current
        LaunchedEffect(current.key) { if (transition != null) focus.clearFocus(force = true) }
        Box(Modifier.fillMaxSize().clipToBounds()) {
            val layers = if (transition == null) listOfNotNull(previousRoot, current) else listOf(transition.lower, transition.upper)
            for (route in layers) key(route.key) {
                val active = route == current
                val upper = route == transition?.upper
                val layer = when {
                    transition == null -> Modifier
                    transition.tabChange -> Modifier.graphicsLayer {
                        alpha = if (upper) page.opacity else 1f - page.opacity
                    }
                    upper -> Modifier.graphicsLayer {
                        alpha = page.opacity
                        translationX = slideOffset(page.position, direction)
                    }
                    else -> Modifier.clipBehindSlide { page.position }
                }
                NavigationLayer(active, layer, placed = active || transition != null) { content(route, active) }
            }
        }
    }
}

/** Paint the departing content only in the strip uncovered by the sliding pane. */
internal fun Modifier.clipBehindSlide(position: () -> Float) = drawWithContent {
    val covered = size.width * position()
    if (layoutDirection == LayoutDirection.Rtl) {
        clipRect(left = covered) { this@drawWithContent.drawContent() }
    } else {
        clipRect(right = size.width - covered) { this@drawWithContent.drawContent() }
    }
}

internal fun GraphicsLayerScope.slideOffset(position: Float, layoutDirection: LayoutDirection) =
    size.width * (1f - position) * if (layoutDirection == LayoutDirection.Rtl) -1 else 1

@Composable
internal fun NavigationLayer(
    active: Boolean,
    modifier: Modifier = Modifier,
    placed: Boolean = true,
    content: @Composable () -> Unit,
) {
    // An unplaced subtree keeps its measured rows but cannot draw or intercept touches.
    val placement = if (placed) Modifier else Modifier.layout { _, constraints ->
        layout(constraints.maxWidth, constraints.maxHeight) {}
    }
    val access = if (active) Modifier else Modifier.clearAndSetSemantics {}
        .focusProperties { onEnter = { cancelFocusChange() } }.focusGroup()
    Box(placement.then(modifier).fillMaxSize().then(access)) {
        CompositionLocalProvider(LocalBackEnabled provides (active && LocalBackEnabled.current)) {
            content()
        }
        if (!active) Box(Modifier.matchParentSize().pointerInput(Unit) {})
    }
}

@Composable
internal fun rememberNavigationMotion(
    sheet: PlayerSheetState,
    back: PredictiveBackState<String>,
    initial: PageRoute,
    queueOpen: Boolean,
): NavigationMotion {
    val scope = rememberCoroutineScope()
    val tokens = LocalSkinTokens.current
    val motion = remember(sheet) { NavigationMotion(back, scope, tokens, initial, queueOpen) }
    val target = back.target
    SideEffect { motion.sync(initial, queueOpen, target) }
    DisposableEffect(motion) { onDispose { motion.dispose() } }
    return motion
}

internal class TabActions(private val scope: CoroutineScope) {
    var scroll: (suspend () -> Unit)? = null
    var focusSearch by mutableStateOf(false)

    fun select(next: AppDestination, current: AppDestination, stack: CollectionStack, bottomTap: Boolean) {
        focusSearch = next != current && next == AppDestination.Search && stack.top == null
        if (next != current) return
        if (stack.top != null) {
            stack.clear()
        } else if (bottomTap) {
            scroll?.let { action -> scope.launch { action() } }
        }
    }
}

internal val LocalTabActions = compositionLocalOf<TabActions?> { null }

@Composable
internal fun OnTabReselected(scroll: suspend () -> Unit) {
    val actions = LocalTabActions.current ?: return
    val latest by rememberUpdatedState(scroll)
    DisposableEffect(actions) {
        actions.scroll = { latest() }
        onDispose { actions.scroll = null }
    }
}

@Composable
internal fun rememberTabScrollState(): ScrollState {
    val state = rememberScrollState()
    OnTabReselected { state.scrollTo(0) }
    return state
}
