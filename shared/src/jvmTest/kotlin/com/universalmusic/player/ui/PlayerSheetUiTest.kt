package com.universalmusic.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.universalmusic.player.app.RemoteDeviceView
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.settings.SkinChoice
import com.universalmusic.player.data.settings.ThemeMode
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.ui.components.MiniPlayerBar
import com.universalmusic.player.ui.navigation.AppDestination
import com.universalmusic.player.ui.screens.LibraryCollapsingHeader
import com.universalmusic.player.ui.screens.LibraryHeaderOffset
import com.universalmusic.player.ui.screens.LibraryPresenter
import com.universalmusic.player.ui.screens.LibraryScreen
import com.universalmusic.player.ui.screens.LibraryTab
import com.universalmusic.player.ui.screens.NowPlayingArtwork
import com.universalmusic.player.ui.screens.NowPlayingArtworkFrame
import com.universalmusic.player.ui.screens.NowPlayingProgress
import com.universalmusic.player.ui.screens.PlayerLight
import com.universalmusic.player.ui.screens.RemoteNowPlaying
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalTestApi::class)
class PlayerSheetUiTest {
    @Test fun caelestiaCloseNeverRemountsAndRemeasureKeepsMomentum() = runComposeUiTest {
        lateinit var sheet: PlayerSheetState
        lateinit var control: PlayerSheetState
        setContent {
            val scope = rememberCoroutineScope()
            fun newSheet() = PlayerSheetState(800f, mutableStateOf(true), scope, skinTokens(Skin.CAELESTIA), PredictiveBackState())
            sheet = remember { newSheet() }
            control = remember { newSheet() }
        }
        mainClock.autoAdvance = false
        runOnIdle {
            for (state in listOf(sheet, control)) {
                state.move(400f)
                state.release(3600f)
            }
        }
        mainClock.advanceTimeBy(32)
        runOnIdle { sheet.mini = Rect(0f, 600f, 44f, 644f) }
        mainClock.advanceTimeByFrame()
        val drift = sheet.fraction - control.fraction
        var closed = false
        repeat(70) {
            mainClock.advanceTimeByFrame()
            runOnIdle {
                if (closed) assertTrue(!control.visible, "Sheet reappeared after closing")
                closed = !control.visible
            }
        }
        assertTrue(closed)
        assertEquals(0f, drift, .001f, "Remeasure changed the spring trajectory")
        assertEquals(0f, sheet.fraction)
    }

    @Test fun bufferingDoesNotMoveTheMiniCoverOrResizeTheBar() = runComposeUiTest {
        val buffering = mutableStateOf(false)
        var cover = Rect.Zero
        setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                MiniPlayerBar("Song", "Artist", null, false, null, {}, {}, {},
                    buffering = buffering.value, modifier = Modifier.testTag("mini"),
                    onCoverBounds = { cover = it })
            }
        }
        val mini = onNodeWithTag("mini")
        val bounds = mini.fetchSemanticsNode().boundsInRoot
        val initial = runOnIdle { cover }
        for (loading in listOf(true, false)) {
            runOnIdle { buffering.value = loading }
            assertEquals(bounds, mini.fetchSemanticsNode().boundsInRoot)
            runOnIdle { assertEquals(initial, cover) }
        }
    }

    @Test fun disabledSwipeResistsAndLeavesCoverAtRest() = runComposeUiTest {
        val enabled = mutableStateOf(false)
        val positions = mutableListOf<Rect>()
        setContent {
            val sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(false) })
            Box(Modifier.size(400.dp, 80.dp).background(Color.Black).testTag("card")
                .miniGestures(sheet, { null }, null, if (enabled.value) ({}) else null)
                .background(Color.Red)) {
                Box(Modifier.size(44.dp).onGloballyPositioned { positions += it.boundsInRoot() })
            }
        }
        val card = onNodeWithTag("card")
        for (available in listOf(false, true)) {
            enabled.value = available
            waitForIdle()
            val rest = positions.last()
            card.performTouchInput { down(center); moveBy(Offset(-120f, 0f)) }
            val image = card.captureToImage().toPixelMap()
            assertEquals(if (available) Color.Black else Color.Red, image[330, 40])
            assertEquals(Color.Black, image[395, 40])
            assertEquals(rest, positions.last())
            card.performTouchInput { up() }
        }
    }

    @Test fun shortFlickCommitsAndButtonSlipsStillPlay() = runComposeUiTest {
        val actions = mutableListOf<String>()
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
            MiniPlayerBar("Song", "Artist", null, false, null, {}, { actions += "toggle" }, { actions += "next" },
                sheet = sheet, modifier = Modifier.testTag("mini"))
        }
        onNodeWithTag("mini").performTouchInput { swipe(center, center - Offset(width * .18f, 0f), 64) }
        onNodeWithContentDescription("Play").performTouchInput { down(center); moveBy(Offset(20f, 0f)); up() }
        assertEquals(listOf("next", "toggle"), actions)
    }

    @Test fun noticeClearsBothBarsAndLeavesTabsTappable() = runDesktopComposeUiTest(width = 412, height = 914) {
        var selected: AppDestination? = null
        val actions = RecordedTrackActions().presenter
        actions.addToQueue(track("Song", "Mira", provider = ProviderId.LOCAL))
        setContent {
            val sheet = rememberPlayerSheet(412.dp, 914.dp, remember { mutableStateOf(false) })
            AppScaffold(sheet, false, false, {}, false, {}, {}, actions, bottomBar = {
                Box(Modifier.testTag("bars")) {
                    PlayerBottomBar(sheet, true, AppDestination.Home, { selected = it }) {
                        MiniPlayerBar("Sea", "Mira", null, false, null, {}, {}, {}, sheet = sheet)
                    }
                }
            }) {}
        }
        onNodeWithText("Library").performTouchInput { click() }
        assertEquals(AppDestination.Library, selected)
        val notice = onNodeWithText("Added to queue: Song").fetchSemanticsNode().boundsInRoot
        assertTrue(notice.bottom <= onNodeWithTag("bars").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun skinSwapRetainsCoverAndRotationCancelsTheDrag() = runComposeUiTest {
        val skin = mutableStateOf(SkinChoice.FOLIO)
        val height = mutableStateOf(800.dp)
        val open = mutableStateOf(false)
        lateinit var sheet: PlayerSheetState
        setContent {
            KainosTheme(AppSettings(skin = skin.value), "Android") {
                sheet = rememberPlayerSheet(412.dp, height.value, open)
            }
        }
        val cover = Rect(20f, 600f, 64f, 644f)
        runOnIdle { sheet.mini = cover }
        skin.value = SkinChoice.CAELESTIA
        runOnIdle {
            assertEquals(cover, sheet.mini)
            sheet.move(-450f)
            assertEquals(.75f, sheet.fraction)
        }
        val old = sheet
        height.value = 412.dp
        runOnIdle {
            old.release(-1000f)
            assertTrue(old !== sheet)
            assertTrue(!old.dragging)
            assertEquals(0f, sheet.fraction)
        }
        waitForIdle()
        assertTrue(!open.value)
    }

    private class BackEvents : BackHost {
        val plain = mutableListOf<() -> Unit>()
        var preview: (() -> PredictiveBackState<*>.Gesture)? = null

        @Composable override fun plain(enabled: Boolean, onBack: () -> Unit) {
            val latest = rememberUpdatedState(onBack)
            DisposableEffect(enabled) {
                val handler = { latest.value() }
                if (enabled) plain.add(handler)
                onDispose { plain.remove(handler) }
            }
        }

        @Composable override fun predictive(enabled: Boolean, start: () -> PredictiveBackState<*>.Gesture) {
            val latest = rememberUpdatedState(start)
            DisposableEffect(enabled) {
                if (enabled) preview = { latest.value() }
                onDispose { preview = null }
            }
        }
    }

    @Test fun notificationAboveScannerAndQueueBackFollowVisibleLayers() = runComposeUiTest {
        val events = BackEvents()
        val open = mutableStateOf(false)
        val queue = mutableStateOf(false)
        var scanning = true
        lateinit var sheet: PlayerSheetState
        setContent {
            CompositionLocalProvider(LocalBackHost provides events) {
                sheet = rememberPlayerSheet(412.dp, 800.dp, open)
                AppScaffold(sheet, queue.value, open.value, { queue.value = false }, false,
                    player = { Text("Player", Modifier.clickable { queue.value = true }) },
                    queue = { Text("Queue") }, actions = remember { RecordedTrackActions().presenter },
                    bottomBar = {},
                ) {
                    PlatformBackHandler(scanning) { scanning = false }
                    Text("Scan pairing code")
                }
            }
        }
        runOnIdle { sheet.settle(true) }
        onNodeWithText("Player").performClick()
        onNodeWithText("Queue").assertIsDisplayed()
        runOnIdle {
            assertEquals(null, events.preview)
            events.plain.single().invoke()
        }
        onNodeWithText("Player").assertIsDisplayed()
        runOnIdle {
            assertTrue(events.plain.isEmpty())
            val gesture = checkNotNull(events.preview).invoke()
            gesture.update(.5f, 100)
            assertEquals(.5f, sheet.fraction)
            gesture.cancel()
        }
        runOnIdle {
            assertEquals(1f, sheet.fraction)
            checkNotNull(events.preview).invoke().commit()
        }
        onNodeWithText("Scan pairing code").assertIsDisplayed()
        runOnIdle {
            assertTrue(scanning)
            events.plain.single().invoke()
            assertTrue(!scanning)
        }
    }

    @Test fun queueCloseRestoresScannerBackAndInputBeforeTheLastFrame() = runComposeUiTest {
        val events = BackEvents()
        val open = mutableStateOf(false)
        val queue = mutableStateOf(true)
        var scanning = true
        var taps = 0
        lateinit var motion: NavigationMotion
        setContent {
            CompositionLocalProvider(LocalBackHost provides events) {
                val scope = rememberCoroutineScope()
                val stack = remember { emptyPages(scope) }
                val back = remember { PredictiveBackState<String>() }
                val sheet = rememberPlayerSheet(412.dp, 800.dp, open, back)
                motion = rememberNavigationMotion(sheet, back, PageRoute(AppDestination.Settings, stack), queue.value)
                AppScaffold(sheet, queue.value, false, { check(queue.value); queue.value = false }, true,
                    player = {}, queue = { Text("Queue") }, actions = remember { RecordedTrackActions().presenter },
                    navigation = motion, bottomBar = {},
                ) {
                    PlatformBackHandler(scanning) { scanning = false }
                    Text("Scan", Modifier.clickable { taps++ })
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        runOnIdle { checkNotNull(events.preview).invoke().commit() }
        mainClock.advanceTimeBy(80)
        runOnIdle {
            assertTrue(motion.queueVisible && !queue.value)
            events.plain.last().invoke()
            assertTrue(!scanning)
        }
        onNodeWithText("Queue").assertDoesNotExist()
        onNodeWithText("Scan").performTouchInput { click() }
        mainClock.advanceTimeByFrame()
        runOnIdle { assertEquals(1, taps) }
    }

    @Test fun backDuringCloseReachesScanner() = runComposeUiTest {
        val events = BackEvents()
        val open = mutableStateOf(true)
        var scanning = true
        lateinit var sheet: PlayerSheetState
        setContent {
            CompositionLocalProvider(LocalBackHost provides events) {
                sheet = rememberPlayerSheet(412.dp, 800.dp, open)
                AppScaffold(sheet, false, open.value, {}, true, {}, {}, remember { RecordedTrackActions().presenter },
                    bottomBar = {}) {
                    PlatformBackHandler(scanning) { scanning = false }
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        runOnIdle { checkNotNull(events.preview).invoke().commit() }
        mainClock.advanceTimeBy(80)
        runOnIdle {
            assertTrue(sheet.visible && !open.value)
            events.plain.last().invoke()
            assertTrue(!scanning)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun bannerResizePreservesHeaderOffset() = runComposeUiTest {
        val short = mutableStateOf(false)
        val height = mutableStateOf(0)
        lateinit var header: TopAppBarState
        setContent {
            header = rememberTopAppBarState()
            LibraryHeaderOffset(header, LibraryTab.Songs, short.value, height.value)
        }
        for (landscape in listOf(false, true)) {
            runOnIdle {
                short.value = landscape
                height.value = 0
            }
            runOnIdle { height.value = 160 }
            runOnIdle {
                assertEquals(if (landscape) -160f else 0f, header.heightOffset)
                header.heightOffset = -65f
                header.contentOffset = -420f
            }
            for (px in listOf(220, 160)) {
                runOnIdle { height.value = px }
                runOnIdle {
                    assertEquals(-65f, header.heightOffset)
                    assertEquals(-420f, header.contentOffset)
                }
            }
        }
    }

    @Test fun localCoverKeepsFirstDragBounds() = coverBounds(false)
    @Test fun remoteCoverKeepsFirstDragBounds() = coverBounds(true)

    private fun coverBounds(remote: Boolean) = runDesktopComposeUiTest(width = 412, height = 600) {
        val playback = MutableStateFlow(NowPlayingState())
        lateinit var layout: PlayerSheetLayout
        setContent {
            val sheet = rememberPlayerSheet(412.dp, 600.dp, remember { mutableStateOf(false) })
            layout = remember { PlayerSheetLayout(sheet) }
            CompositionLocalProvider(LocalPlayerSheet provides layout, LocalDensity provides Density(1f, 2f)) {
                Column(Modifier.fillMaxSize().onGloballyPositioned { layout.root = it }) {
                    if (remote) {
                        RemoteNowPlaying(RemoteDeviceView("pc", "PC", true, true, null, 0, null),
                            false, 412.dp, true, true, Color.Blue, {}, {}, {})
                    } else {
                        NowPlayingArtwork("Song", null, 412.dp, true, true, Color.Blue, {})
                        NowPlayingProgress(playback) {}
                        Box(Modifier.height(180.dp))
                    }
                }
            }
        }
        val closed = runOnIdle { checkNotNull(layout.cover()) }
        assertTrue(closed.width > 0f)
        runOnIdle { layout.state.move(-1f) }
        runOnIdle { assertEquals(closed, layout.cover()) }
    }

    @Test fun translucentSheetKeepsMeasuredMiniAndTabsOverSkinGround() = runDesktopComposeUiTest(width = 400, height = 500) {
        val skin = mutableStateOf(SkinChoice.FOLIO)
        val window = mutableStateOf(Color(0xFFFAFAF1))
        lateinit var sheet: PlayerSheetState
        setContent {
            sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(false) })
            KainosTheme(AppSettings(skin = skin.value, themeMode = ThemeMode.DARK), "Android") {
                Box(Modifier.fillMaxSize().background(window.value)) {
                    PlayerLayers(sheet, false, {}, {}, {}) { modifier ->
                        Box(modifier.fillMaxSize()) {
                            Column(Modifier.align(Alignment.BottomStart).slideBar(sheet).size(160.dp).background(Color.Black)) {
                                Box(Modifier.size(80.dp).onGloballyPositioned { sheet.mini = it.boundsInRoot() }
                                    .miniGestures(sheet, { null }, null, null).background(Color.Blue))
                                Box(Modifier.size(80.dp).background(Color.Green))
                            }
                        }
                    }
                }
            }
        }
        for (choice in listOf(SkinChoice.FOLIO, SkinChoice.CAELESTIA)) {
            skin.value = choice
            val travel = runOnIdle { checkNotNull(sheet.mini).top }
            runOnIdle { sheet.move(travel) }
            for (distance in listOf(10f, travel * .05f, travel * .2f, travel * .5f)) {
                runOnIdle { sheet.move(sheet.fraction * travel - distance) }
                val fraction = distance / travel
                val label = "$choice at $fraction"
                window.value = Color(0xFFFAFAF1)
                val frame = onRoot().captureToImage().toPixelMap()
                if (fraction < .25f) {
                    val remaining = 1f - 4f * fraction
                    assertEquals(remaining * (1f - fraction), frame[40, 390].blue - frame[120, 390].blue, .01f, "$label mini")
                    assertEquals(remaining, frame[40, 480].green - frame[120, 480].green, .01f, "$label tabs")
                }
                window.value = Color.Black
                val alternate = onRoot().captureToImage().toPixelMap()
                for (y in 0 until frame.height) for (x in 0 until frame.width) {
                    if (frame[x, y] != alternate[x, y]) error("$label window visible at ($x, $y)")
                }
            }
        }
    }

    @Test fun fadingSheetBlendsOnceAllTheWayToTheBottomEdge() = runDesktopComposeUiTest(width = 400, height = 500) {
        lateinit var sheet: PlayerSheetState
        setContent {
            sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(false) })
            PlayerLayers(sheet, false, player = {
                Box(Modifier.fillMaxSize().background(Color.Red).background(Color.Green))
            }, queue = {}, notice = {}) { modifier -> Box(modifier.fillMaxSize().background(Color.Blue)) }
        }
        runOnIdle {
            sheet.mini = Rect(20f, 400f, 60f, 440f)
            sheet.move(-50f)
        }
        val pixels = onRoot().captureToImage().toPixelMap()
        assertEquals(Color.Blue, pixels[100, 349])
        for (y in listOf(350, 425, 499)) {
            val color = pixels[100, y]
            assertEquals(0f, color.red, .01f)
            assertEquals(.5f, color.green, .01f)
            assertEquals(.5f, color.blue, .01f)
        }
    }

    @Test fun steadyDownwardDragTracksEveryFingerStep() = runDesktopComposeUiTest(width = 400, height = 500) {
        lateinit var sheet: PlayerSheetState
        setContent {
            sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(true) })
            PlayerLayers(sheet, false, player = {
                Column(Modifier.fillMaxSize().background(Color.Red).verticalScroll(rememberScrollState())) {
                    Box(Modifier.height(800.dp))
                }
            }, queue = {}, notice = {}) { modifier -> Box(modifier.fillMaxSize().background(Color.Blue)) }
        }
        val root = onRoot()
        root.performTouchInput { down(Offset(180f, 60f)); moveBy(Offset(0f, 60f)) }
        waitForIdle()
        val start = sheet.translation
        assertTrue(start > 0f)
        repeat(8) { step ->
            root.performTouchInput { moveBy(Offset(0f, 24f)) }
            waitForIdle()
            assertEquals(start + (step + 1) * 24f, sheet.translation, .1f, "Step $step")
        }
        val edge = sheet.translation.toInt()
        val pixels = root.captureToImage().toPixelMap()
        assertEquals(Color.Blue, pixels[180, edge - 2])
        assertEquals(Color.Red, pixels[180, edge + 2])
        repeat(4) { step ->
            root.performTouchInput { moveBy(Offset(0f, -24f)) }
            waitForIdle()
            assertEquals(start + (7 - step) * 24f, sheet.translation, .1f)
        }
        root.performTouchInput { up() }
        waitForIdle()
        assertEquals(1f, sheet.fraction)
    }

    @Test fun draggingTheSheetDoesNotRedrawStaticLibraryContent() = runDesktopComposeUiTest(width = 400, height = 500) {
        lateinit var sheet: PlayerSheetState
        var draws = 0
        setContent {
            sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(false) })
            PlayerLayers(sheet, false, {}, {}, {}) { modifier ->
                Box(modifier.fillMaxSize().drawBehind { draws++ })
            }
        }
        runOnIdle { sheet.move(-150f) }
        onRoot().captureToImage()
        val initial = draws
        assertTrue(initial > 0)
        repeat(4) {
            runOnIdle { sheet.move(-35f) }
            onRoot().captureToImage()
        }
        assertEquals(initial, draws)
    }

    @Test fun missingArtistLeavesOnlyTheSourceInTheMiniPlayer() = runComposeUiTest {
        setContent { MiniPlayerBar("Song", "", null, false, "Local library", {}, {}, {}) }
        onNodeWithText("Local library", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun halfwayDragClipsLibraryAndFadesMiniOnce() = runDesktopComposeUiTest(width = 400, height = 500) {
        val skin = mutableStateOf(SkinChoice.FOLIO)
        val below = mutableStateOf(Color.Red)
        lateinit var sheet: PlayerSheetState
        setContent {
            sheet = rememberPlayerSheet(400.dp, 500.dp, remember { mutableStateOf(false) })
            val mode = if (skin.value == SkinChoice.FROST) ThemeMode.LIGHT else ThemeMode.DARK
            KainosTheme(AppSettings(skin = skin.value, themeMode = mode), "Android") {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    PlayerLayers(sheet, false, {}, {}, {}) { modifier ->
                        Box(modifier.fillMaxSize().background(below.value)) {
                            Box(Modifier.size(80.dp).miniGestures(sheet, { null }, null, null).background(Color.Blue))
                        }
                    }
                }
            }
        }
        for (choice in listOf(SkinChoice.FOLIO, SkinChoice.CAELESTIA, SkinChoice.FROST, SkinChoice.NYX)) {
            skin.value = choice
            runOnIdle { sheet.move(500f) }
            for (fraction in listOf(.5f, 1f)) {
                runOnIdle { sheet.move(-250f) }
                below.value = Color.Red
                val pixels = onRoot().captureToImage().toPixelMap()
                if (fraction == .5f) {
                    assertEquals(Color.Red, pixels[150, 100], choice.name)
                    assertEquals(.5f, pixels[40, 40].blue, .01f, choice.name)
                }
                below.value = Color.Green
                assertEquals(pixels[150, 350], onRoot().captureToImage().toPixelMap()[150, 350], "$choice at $fraction")
            }
        }
    }

    @Test fun closedSheetStopsProgressUntilVisible() = runComposeUiTest {
        val playback = MutableStateFlow(NowPlayingState())
        lateinit var sheet: PlayerSheetState
        setContent {
            sheet = rememberPlayerSheet(412.dp, 800.dp, remember { mutableStateOf(false) })
            PlayerLayers(sheet, false, player = {
                NowPlayingProgress(playback) {}
            }, queue = {}, notice = {}, scaffold = {})
        }
        runOnIdle {
            assertEquals(0, playback.subscriptionCount.value)
            sheet.move(-200f)
        }
        runOnIdle {
            assertEquals(1, playback.subscriptionCount.value)
            sheet.release(2000f)
        }
        runOnIdle { assertEquals(0, playback.subscriptionCount.value) }
    }

    @OptIn(ExperimentalComposeRuntimeApi::class, InternalComposeApi::class)
    @Composable
    private fun observeCompositions(onEnter: () -> Unit) {
        val composition = currentComposer.composition
        DisposableEffect(composition) {
            val handle = composition.setObserver(object : CompositionObserver {
                override fun onBeginComposition(composition: ObservableComposition) {}
                override fun onScopeEnter(scope: RecomposeScope) { onEnter() }
                override fun onReadInScope(scope: RecomposeScope, value: Any) {}
                override fun onScopeExit(scope: RecomposeScope) {}
                override fun onEndComposition(composition: ObservableComposition) {}
                override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) {}
                override fun onScopeDisposed(scope: RecomposeScope) {}
            })
            onDispose { handle?.dispose() }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun libraryHeaderMovesTheListWithoutRecomposition() = runComposeUiTest {
        var compositions = 0
        lateinit var header: TopAppBarState
        setContent {
            observeCompositions { compositions++ }
            val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
            header = behavior.state
            Column {
                LibraryCollapsingHeader(behavior, 100, {}) { Box(Modifier.size(100.dp)) }
                Box(Modifier.size(20.dp).testTag("first"))
            }
        }
        val first = onNodeWithTag("first")
        fun top() = first.fetchSemanticsNode().boundsInRoot.top
        assertEquals(100f, top())
        val initial = compositions
        for (offset in listOf(-25f, -65f, -100f, 0f)) {
            runOnIdle { header.heightOffset = offset }
            assertEquals(100f + offset, top())
        }
        assertEquals(initial, compositions)
    }

    @Test fun albumLightMovesWithoutRecomposingDuringDrag() = runComposeUiTest {
        val light = mutableStateOf(Color.Red)
        var compositions = 0
        lateinit var sheet: PlayerSheetState
        setContent {
            observeCompositions { compositions++ }
            sheet = rememberPlayerSheet(500.dp, 500.dp, remember { mutableStateOf(false) })
            val layout = remember(sheet) { PlayerSheetLayout(sheet) }
            CompositionLocalProvider(LocalPlayerSheet provides layout) {
                Box(Modifier.size(500.dp).onGloballyPositioned { layout.root = it }) {
                    PlayerLight(light.value, Rect(0f, 0f, 500f, 500f), null)
                    Box(Modifier.size(200.dp).align(Alignment.Center).onGloballyPositioned(layout::measureCover))
                }
            }
        }
        light.value = Color.Blue
        runOnIdle {
            sheet.mini = Rect(20f, 400f, 60f, 440f)
            sheet.move(-100f)
        }
        waitForIdle()
        fun glow() = onRoot().captureToImage().toPixelMap()[100, 100].alpha
        val initial = glow()
        val before = compositions
        repeat(5) {
            runOnIdle { sheet.move(-40f) }
            mainClock.advanceTimeByFrame()
        }
        waitForIdle()
        assertTrue(before > 0)
        assertEquals(0, compositions - before)
        assertTrue(initial > glow())
    }

    @Test fun glassShowsOnlyTheTopLayer() = runComposeUiTest {
        val skin = mutableStateOf(SkinChoice.FROST)
        val queue = mutableStateOf(false)
        val below = mutableStateOf(Color.Red)
        val player = mutableStateOf(Color.Transparent)
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(true), scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
            KainosTheme(AppSettings(skin = skin.value), "Android") {
                PlayerLayers(sheet, queue.value, player = {
                    Box(Modifier.fillMaxSize().background(player.value))
                }, queue = {}, notice = {}) { modifier ->
                    Box(modifier.fillMaxSize().background(below.value))
                }
            }
        }
        fun pixel() = onRoot().captureToImage().toPixelMap()[50, 50]
        for (choice in listOf(SkinChoice.FROST, SkinChoice.NYX, SkinChoice.FOLIO, SkinChoice.CAELESTIA)) {
            skin.value = choice
            queue.value = false
            player.value = Color.Transparent
            below.value = Color.Red
            val open = pixel()
            below.value = Color.Green
            assertEquals(open, pixel(), "Library leaked through $choice player")
            queue.value = true
            val queued = pixel()
            player.value = Color.Blue
            assertEquals(queued, pixel(), "Player leaked through $choice Queue")
        }
    }

    @Test fun landscapeKeepsBothBarsAndPlayableRows() = landscape(SkinChoice.FOLIO, 1f)
    @Test fun largeLandscape() = landscape(SkinChoice.FOLIO, 2f)
    @Test fun tidelightLandscape() = landscape(SkinChoice.TIDELIGHT, 1.3f)
    @Test fun largeNyxLandscape() = landscape(SkinChoice.NYX, 2f)

    private fun landscape(skin: SkinChoice, scale: Float) = runDesktopComposeUiTest(width = 914, height = 412) {
        val played = mutableListOf<Int>()
        setContent {
            val scope = rememberCoroutineScope()
            val library = remember {
                LibraryPresenter(
                    settings = MutableStateFlow(AppSettings()), updateSettings = {},
                    localTracks = MutableStateFlow(localTracks(30)), localState = MutableStateFlow(ProviderState.AVAILABLE),
                    savedTracks = MutableStateFlow(emptyList()), favorites = MutableStateFlow(emptySet()),
                    spotifyTracks = MutableStateFlow(emptyList()), spotifyPlaylists = MutableStateFlow(emptyList()),
                    kainosPlaylistRows = MutableStateFlow(emptyList()), homePins = MutableStateFlow(emptyList()),
                    spotifyLibraryLoading = MutableStateFlow(false), spotifyLibraryError = MutableStateFlow(null),
                    spotifyState = MutableStateFlow(ProviderState.UNAVAILABLE), downloads = MutableStateFlow(emptyMap()),
                    onTrackAvailability = {
                        TrackAvailabilityInfo(TrackAvailability.AVAILABLE_LOCALLY, "Local", PlaybackSourceKind.LOCAL_FILE, "Local")
                    },
                    scope = scope,
                )
            }
            val tabs = remember { TabActions(scope) }
            val stack = remember { emptyPages(scope) }
            CompositionLocalProvider(LocalDensity provides Density(1f, scale), LocalTabActions provides tabs) {
                KainosTheme(AppSettings(skin = skin), "Android") {
                    val sheet = rememberPlayerSheet(914.dp, 412.dp, remember { mutableStateOf(false) })
                    val actions = remember { RecordedTrackActions().presenter }
                    AppScaffold(sheet, false, false, {}, false, {}, {}, actions,
                        contentInsets = WindowInsets(0, 24, 0, 24),
                        bottomBar = {
                            PlayerBottomBar(sheet, true, AppDestination.Library, {
                                tabs.select(it, AppDestination.Library, stack, bottomTap = true)
                            }, WindowInsets(0, 0, 0, 24)) {
                                MiniPlayerBar("Sea", "Mira", null, false, null, {}, {}, {}, sheet = sheet)
                            }
                        },
                    ) { padding ->
                        Box(Modifier.padding(padding)) {
                            LibraryScreen(remember { MutableStateFlow("") }, { "" }, library, { _, i -> played += i },
                                actions, shortWindow = sheet.shortWindow)
                        }
                    }
                }
            }
        }
        onNodeWithText("Sea", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Settings", useUnmergedTree = true).assertIsDisplayed()
        val list = onNode(hasScrollToIndexAction())

        fun tapSong(name: String) {
            val row = onNodeWithText(name)
            val bounds = row.fetchSemanticsNode().boundsInRoot
            val height = row.fetchSemanticsNode().size.height
            assertEquals(height.toFloat(), bounds.height, .1f, "Clipped row: $bounds")
            assertTrue(bounds.height >= 48f, "Clipped row: $bounds")
            row.performTouchInput { click() }
        }
        tapSong("Song 000")
        list.performTouchInput { swipeDown() }
        mainClock.advanceTimeBy(600)
        onNodeWithText("Favorites only").assertIsDisplayed()
        onRoot().performTouchInput { swipe(Offset(400f, 200f), Offset(400f, 25f)) }
        mainClock.advanceTimeBy(600)
        list.performTouchInput { swipeUp() }
        mainClock.advanceTimeBy(800)
        list.performScrollToIndex(30)
        tapSong("Song 029")
        assertEquals(listOf(0, 29), played)
        onNode(hasText("Library") and isSelected()).performTouchInput { click() }
        mainClock.advanceTimeBy(600)
        onNodeWithText("Favorites only").assertIsDisplayed()
        // At double font scale the expanded header can fill the short viewport.
        // At 1.3x the first row must already be visible. A fling here would scroll past it.
        if (scale >= 2f) {
            onRoot().performTouchInput { swipe(Offset(400f, 200f), Offset(400f, 25f)) }
            mainClock.advanceTimeBy(600)
        }
        onNodeWithText("Song 000").assertIsDisplayed()
        assertEquals(listOf(0, 29), played)
    }

    @Test fun coverTracksTheMeasuredMidpointInRootCoordinates() = runComposeUiTest {
        lateinit var sheet: PlayerSheetState
        setContent {
            val scope = rememberCoroutineScope()
            sheet = remember {
                PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO), PredictiveBackState()).apply {
                    mini = Rect(20f, 400f, 60f, 440f)
                }
            }
            Box(Modifier.size(500.dp)) {
                PlayerLayers(sheet, false, player = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        NowPlayingArtworkFrame("Cover", null, Color.Blue, Modifier.size(200.dp))
                    }
                }, queue = {}, notice = {}, scaffold = {})
            }
        }
        runOnIdle { sheet.move(-200f) }
        val cover = onNodeWithContentDescription("Cover").fetchSemanticsNode().boundsInRoot
        assertEquals(Rect(85f, 275f, 205f, 395f), cover)
    }

    @Test fun slipTapAndSwipesExcludeButtonsAndCancelWithoutClicking() = runComposeUiTest {
        val actions = mutableListOf<String>()
        val enabled = mutableStateOf(false)
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
            MiniPlayerBar("Song", "Artist", null, false, null,
                onOpen = { actions += "open" }, onToggle = { actions += "toggle" },
                onNext = { actions += "next" }, onPrevious = { actions += "previous" },
                sheet = sheet, canSkipNext = enabled.value, modifier = Modifier.testTag("mini"))
        }
        val card = onNodeWithTag("mini")
        card.performTouchInput { down(center); moveBy(Offset(1f, 1f)); up() }
        onNodeWithContentDescription("Play").performTouchInput { click() }
        onNodeWithContentDescription("Next").performTouchInput { click() }
        card.performTouchInput { swipeLeft() }
        card.performTouchInput { down(center); moveBy(Offset(-width * .4f, 0f)); up() }
        card.performTouchInput {
            down(center)
            moveBy(Offset(width * .4f, 0f))
            down(1, center)
            up(1)
            up()
        }
        waitForIdle()
        assertEquals(listOf("open", "toggle"), actions)
        enabled.value = true
        waitForIdle()
        card.performTouchInput { down(center); moveBy(Offset(-width * .4f, 0f)); up() }
        card.performTouchInput { down(centerLeft + Offset(32f, 0f)); moveBy(Offset(width * .4f, 0f)); up() }
        onNodeWithContentDescription("Next").performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf("open", "toggle", "next", "previous", "next"), actions)
    }

    @Test fun bothSystemEdgesKeepTheirGestures() = runComposeUiTest {
        var skips = 0
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
            Box(Modifier.fillMaxSize().testTag("card").miniGestures(
                sheet, { null }, { skips++ }, { skips++ }, WindowInsets(50, 0, 50, 0),
            ))
        }
        onNodeWithTag("card").performTouchInput {
            swipe(centerLeft + Offset(8f, 0f), center)
            swipe(centerRight - Offset(8f, 0f), center)
        }
        assertEquals(0, skips)
    }

    @Test fun reverseLiftScrollAndQueuePreservePlaybackAndLayerOrder() = runComposeUiTest {
        val sessionScope = CoroutineScope(Dispatchers.Unconfined)
        val engine = DelayedSeekEngine()
        val session = PlayerSession(engine, DefaultSourceResolver(), sessionScope)
        val song = track("Sea", "Mira", provider = ProviderId.LOCAL)
        session.play(song)
        val generation = engine.state.value.playGeneration
        val identity = session.nowPlaying.value.queueItemId
        val open = mutableStateOf(false)
        val queue = mutableStateOf(false)
        var taps = 0
        lateinit var sheet: PlayerSheetState
        lateinit var scroll: androidx.compose.foundation.ScrollState
        try {
            setContent {
                val scope = rememberCoroutineScope()
                sheet = remember { PlayerSheetState(500f, open, scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
                Box(Modifier.size(500.dp)) {
                    PlayerLayers(sheet, queue.value, player = {
                        scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().testTag("player").verticalScroll(scroll)) {
                            Text("Open queue", Modifier.clickable { queue.value = true })
                            Box(Modifier.height(1200.dp))
                            Text("Details")
                        }
                    }, queue = {
                        Text("Back", Modifier.clickable { queue.value = false })
                    }, notice = {
                        Box(Modifier.align(Alignment.BottomCenter)) { TrackActionNoticePill("Track added") }
                    }) { modifier ->
                        Box(modifier.size(500.dp).testTag("library").clickable { taps++ }) {
                            Box(Modifier.align(Alignment.BottomCenter).slideBar(sheet)) {
                                DesktopMiniPlayer(session, song, { false }, { sheet.settle(true) }, sheet)
                            }
                        }
                    }
                }
            }
            val library = onNodeWithTag("library")
            library.performTouchInput {
                down(Offset(180f, 460f))
                moveBy(Offset(0f, -250f))
            }
            waitForIdle()
            val travel = checkNotNull(sheet.mini).top
            assertEquals(250f, travel * sheet.fraction, .1f)
            onRoot().performTouchInput { moveBy(Offset(0f, 200f)); up() }
            library.assertExists()
            assertEquals(0f, sheet.fraction)
            library.performTouchInput { swipe(Offset(180f, 460f), Offset(180f, 40f)) }
            onNodeWithTag("player").assertExists()
            library.assertDoesNotExist()
            onNodeWithText("Track added").assertIsDisplayed()
            mainClock.advanceTimeBy(600)
            onNodeWithTag("player").performTouchInput { swipe(Offset(180f, 380f), Offset(180f, 20f)) }
            waitForIdle()
            assertTrue(scroll.value > 100, "scroll was ${scroll.value}")
            onNodeWithTag("player").performTouchInput { swipe(center, center + Offset(0f, 100f)) }
            waitForIdle()
            assertEquals(1f, sheet.fraction)
            onNodeWithText("Open queue").performScrollTo().performClick()
            onNodeWithTag("player").assertDoesNotExist()
            onNodeWithText("Track added").assertIsDisplayed()
            onNodeWithText("Back").performClick()
            onNodeWithTag("player").assertExists()
            onNodeWithTag("player").performTouchInput { swipe(Offset(180f, 20f), Offset(180f, 430f)) }
            library.assertExists()
            assertEquals(0, taps)
            assertEquals(generation, engine.state.value.playGeneration)
            assertEquals(identity, session.nowPlaying.value.queueItemId)
        } finally {
            sessionScope.cancel()
        }
    }
}
