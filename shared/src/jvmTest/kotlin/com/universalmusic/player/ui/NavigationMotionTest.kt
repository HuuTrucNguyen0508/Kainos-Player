package com.universalmusic.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.PlaylistTracksPage
import com.universalmusic.player.domain.model.ProviderEntityRef
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.ui.navigation.AppDestination.*
import com.universalmusic.player.ui.screens.CollectionNavigator
import com.universalmusic.player.ui.screens.CollectionRef
import com.universalmusic.player.ui.screens.CollectionStack
import com.universalmusic.player.ui.screens.PagesOverTab
import com.universalmusic.player.ui.screens.SearchPresenter
import com.universalmusic.player.ui.screens.SearchScreen
import com.universalmusic.player.ui.screens.SettingsFrame
import com.universalmusic.player.ui.screens.rememberTabStateHolder
import com.universalmusic.player.ui.screens.testCollectionCatalog
import com.universalmusic.player.ui.screens.testCollectionStack
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalTestApi::class)
class NavigationMotionTest {
    private val artist = CollectionRef.LibraryArtist("Artist")
    private val album = CollectionRef.LocalAlbum("album", "Album")
    private val available = TrackAvailabilityInfo(TrackAvailability.AVAILABLE_LOCALLY, "Local", PlaybackSourceKind.LOCAL_FILE, "Local")
    private val zero = object : MotionDurationScale { override val scaleFactor = 0f }

    @Test fun switchingBetweenHomeAndLibraryReusesTheListsAndReleasesThemOnExit() = runComposeUiTest {
        val tab = mutableStateOf(Home)
        val mounts = mutableListOf<String>()
        val live = mutableSetOf<String>()
        setContent {
            val scope = rememberCoroutineScope()
            val stack = remember(tab.value) { emptyPages(scope) }
            val sheet = rememberPlayerSheet(412.dp, 800.dp, remember { mutableStateOf(false) })
            val back = remember { PredictiveBackState<String>() }
            val motion = rememberNavigationMotion(sheet, back, PageRoute(tab.value, stack), false)
            motion.Pages { route, _ ->
                LazyColumn {
                    item {
                        DisposableEffect(Unit) {
                            mounts.add(route.key)
                            live.add(route.key)
                            onDispose { live.remove(route.key) }
                        }
                        Text(route.key)
                    }
                }
            }
        }
        for (next in listOf(Library, Home, Library)) {
            runOnIdle { tab.value = next }
            onNodeWithText(next.name).assertIsDisplayed()
            onNodeWithText(if (next == Home) Library.name else Home.name).assertDoesNotExist()
            onAllNodes(hasScrollToIndexAction()).assertCountEquals(1)
        }
        runOnIdle { assertEquals(listOf(Home.name, Library.name), mounts) }
        runOnIdle { tab.value = Settings }
        waitForIdle()
        assertEquals(setOf(Settings.name), live)
    }

    @Test fun queueRowsAreReusedOnlyWithinTheOpenPlayer() = runComposeUiTest {
        val player = mutableStateOf(true)
        val queue = mutableStateOf(false)
        var taps = 0
        var mounts = 0
        var live = false
        setContent {
            val scope = rememberCoroutineScope()
            val stack = remember { emptyPages(scope) }
            val back = remember { PredictiveBackState<String>() }
            val sheet = rememberPlayerSheet(412.dp, 800.dp, player, back)
            val motion = rememberNavigationMotion(sheet, back, PageRoute(Home, stack), queue.value)
            AppScaffold(sheet, queue.value, player.value, {}, false,
                player = { Text("Player", Modifier.fillMaxSize().clickable { taps++ }) }, queue = {
                    LazyColumn {
                        item {
                            DisposableEffect(Unit) {
                                mounts++
                                live = true
                                onDispose { live = false }
                            }
                            Text("Queue row")
                        }
                    }
                }, actions = remember { RecordedTrackActions().presenter }, navigation = motion,
                bottomBar = {}) {}
        }
        runOnIdle { assertEquals(0, mounts) }
        repeat(2) {
            runOnIdle { queue.value = true }
            onNodeWithText("Queue row").assertIsDisplayed()
            runOnIdle { queue.value = false }
            onNodeWithText("Queue row").assertDoesNotExist()
            onNodeWithText("Player").assertIsDisplayed().performTouchInput { click() }
        }
        runOnIdle { assertEquals(2, taps) }
        runOnIdle { assertEquals(1, mounts) }
        runOnIdle { player.value = false }
        waitForIdle()
        assertFalse(live)
    }

    @Test fun onlyAnExplicitRootReselectionScrolls() = runTest {
        val stack = emptyPages(backgroundScope)
        val tabs = TabActions(this)
        var scrolls = 0
        tabs.scroll = { scrolls++ }
        tabs.select(Library, Home, stack, bottomTap = true)
        tabs.select(Settings, Settings, stack, bottomTap = false)
        stack.push(artist)
        stack.push(album)
        tabs.select(Library, Library, stack, bottomTap = true)
        assertNull(stack.top)
        testScheduler.runCurrent()
        assertEquals(0, scrolls)
        tabs.select(Search, Search, stack, bottomTap = true)
        testScheduler.runCurrent()
        assertEquals(1, scrolls)
        assertFalse(tabs.focusSearch)
    }

    @Test fun settingsTapScrollsTheCurrentSectionButDeepLinksDoNotResetIt() = runComposeUiTest {
        lateinit var tabs: TabActions
        lateinit var stack: CollectionStack
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                stack = remember { emptyPages(scope) }
                tabs = remember { TabActions(scope) }
                CompositionLocalProvider(LocalTabActions provides tabs) {
                    SettingsFrame(null) { section, _ ->
                        repeat(60) { Text("$section row $it") }
                    }
                }
            }
        }
        onNodeWithText("Library").performClick()
        onNodeWithText("Library row 50").performScrollTo()
        runOnIdle { tabs.select(Settings, Settings, stack, bottomTap = false) }
        onNodeWithText("Library row 50").assertIsDisplayed()
        runOnIdle { tabs.select(Settings, Settings, stack, bottomTap = true) }
        onNodeWithText("Settings").assertIsDisplayed()
        onNodeWithText("Library row 0").assertIsDisplayed()
    }

    @Test fun zeroScaleTracksThenSnapsAndStaleEpochsCannotPop() = runTest(zero) {
        val stack = emptyPages(backgroundScope)
        stack.push(artist)
        val first = stack.top
        val back = PredictiveBackState<String>()
        val motion = NavigationMotion(back, this, skinTokens(Skin.CAELESTIA), PageRoute(Library, stack), false)
        val stale = motion.previewPage()
        stale.update(.5f, 20)
        motion.showQueue(true)
        stale.commit()
        assertSame(first, stack.top)
        assertEquals(1f, motion.queuePosition)
        var closes = 0
        val queue = motion.previewQueue { closes++ }
        queue.update(.6f, 100)
        assertEquals(.4f, motion.queuePosition, .001f)
        queue.cancel()
        assertEquals(1f, motion.queuePosition)
        val next = motion.previewQueue { closes++ }
        queue.commit()
        next.commit()
        next.commit()
        assertEquals(1, closes)
        assertFalse(motion.queueVisible)
        val interrupted = motion.previewPage()
        stack.push(album)
        motion.show(PageRoute(Library, stack))
        interrupted.commit()
        assertEquals(album, stack.top?.ref)
        motion.previewPage().commit()
        assertTrue(motion.settled)
        assertSame(first, stack.top)
    }

    @Test fun previewKeepsPendingPlayUntilCommitCancelsIt() = runTest(zero) {
        val more = CompletableDeferred<Unit>()
        val songs = localTracks(2)
        val catalog = testCollectionCatalog(Dispatchers.Unconfined, providerPlaylistPage = { _, cursor ->
            if (cursor != null) more.await()
            PlaylistTracksPage(songs, if (cursor == null) "more" else null)
        })
        val stack = testCollectionStack(backgroundScope, catalog)
        stack.push(CollectionRef.ProviderPlaylist(Playlist("spotify-playlist:mix", "Mix", ownerName = "Artist", trackCount = 4,
            source = ProviderEntityRef(ProviderId.SPOTIFY, "mix"))))
        val page = checkNotNull(stack.top)
        val motion = NavigationMotion(PredictiveBackState(), this, skinTokens(Skin.FOLIO), PageRoute(Search, stack), false)
        var plays = 0
        page.presenter.play(0, false) { _, _, _ -> plays++ }
        testScheduler.runCurrent()
        val gesture = motion.previewPage()
        gesture.update(.45f, 100)
        gesture.cancel()
        assertTrue(page.presenter.state.value.preparingPlay)
        assertSame(page, stack.top)
        motion.previewPage().commit()
        more.complete(Unit)
        testScheduler.runCurrent()
        assertNull(stack.top)
        assertEquals(0, plays)
    }

    @Test fun queuedBackShowsTheActualPlayerAndThenPreviewsThePage() = runComposeUiTest {
        var preview: (() -> PredictiveBackState<*>.Gesture)? = null
        val host = object : BackHost {
            @Composable override fun plain(enabled: Boolean, onBack: () -> Unit) { check(!enabled) }
            @Composable override fun predictive(enabled: Boolean, start: () -> PredictiveBackState<*>.Gesture) {
                preview = start.takeIf { enabled }
            }
        }
        val open = mutableStateOf(true)
        val queue = mutableStateOf(true)
        lateinit var stack: CollectionStack
        setContent {
            CompositionLocalProvider(LocalBackHost provides host) {
                val scope = rememberCoroutineScope()
                stack = remember { emptyPages(scope).apply { push(artist) } }
                val pages by stack.stack.collectAsState()
                val back = remember { PredictiveBackState<String>() }
                val sheet = rememberPlayerSheet(412.dp, 800.dp, open, back)
                val motion = rememberNavigationMotion(sheet, back, PageRoute(Library, stack, pages), queue.value)
                AppScaffold(sheet, queue.value, open.value, { queue.value = false }, pages.isNotEmpty(),
                    player = { Text("Playing") }, queue = { Text("Queue") },
                    actions = remember { RecordedTrackActions().presenter }, navigation = motion, bottomBar = {},
                ) { Text("List") }
            }
        }
        val gesture = runOnIdle { checkNotNull(preview).invoke().also { it.update(.5f, 20) } }
        onNodeWithText("Queue").assertIsDisplayed()
        onNodeWithText("Playing").assertDoesNotExist()
        runOnIdle { gesture.cancel() }
        runOnIdle { checkNotNull(preview).invoke().commit() }
        onNodeWithText("Playing").assertIsDisplayed()
        runOnIdle { checkNotNull(preview).invoke().commit() }
        onNodeWithText("List").assertIsDisplayed()
        runOnIdle {
            assertEquals(artist, stack.top?.ref)
            checkNotNull(preview).invoke().commit()
            assertNull(stack.top)
        }
    }

    @Test fun staleQueueBackCannotStopDismissalOrPopAnotherLayer() = runComposeUiTest {
        lateinit var motion: NavigationMotion
        var closes = 0
        setContent {
            val scope = rememberCoroutineScope()
            motion = remember {
                NavigationMotion(PredictiveBackState(), scope, skinTokens(Skin.FOLIO), PageRoute(Home, emptyPages(scope)), true)
            }
        }
        mainClock.autoAdvance = false
        runOnIdle { motion.previewQueue { closes++ }.commit() }
        mainClock.advanceTimeBy(48)
        runOnIdle {
            assertTrue(motion.queueVisible)
            motion.previewQueue { closes++ }.apply { update(.4f, 20); cancel() }
        }
        mainClock.autoAdvance = true
        waitForIdle()
        assertFalse(motion.queueVisible)
        assertEquals(0f, motion.queuePosition)
        runOnIdle { motion.previewQueue { closes++ }.commit() }
        assertEquals(1, closes)
    }

    @Test fun slidingPageKeepsTheSkinAndRevealsOnlyTheUncoveredEdge() = checkPageClip(LayoutDirection.Ltr)
    @Test fun slidingPageMirrorsTheUncoveredEdgeInRtl() = checkPageClip(LayoutDirection.Rtl)

    private fun checkPageClip(direction: LayoutDirection) = runComposeUiTest {
        lateinit var motion: NavigationMotion
        lateinit var stack: CollectionStack
        setContent {
            val scope = rememberCoroutineScope()
            stack = remember { emptyPages(scope) }
            motion = remember {
                NavigationMotion(PredictiveBackState(), scope, skinTokens(Skin.CAELESTIA), PageRoute(Home, stack), false)
            }
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.fillMaxSize().background(Color.Blue)) {
                    motion.Pages { route, _ ->
                        if (route.page == null) Box(Modifier.fillMaxSize().background(Color.Green))
                    }
                }
            }
        }
        mainClock.autoAdvance = false
        runOnIdle { stack.push(artist); motion.show(PageRoute(Home, stack)) }
        mainClock.advanceTimeBy(224)
        val push = onRoot().captureToImage().toPixelMap()
        val edge = if (direction == LayoutDirection.Ltr) 0 else push.width - 1
        assertEquals(Color.Green, push[edge, 10])
        mainClock.advanceTimeBy(200)
        val gesture = runOnIdle { motion.previewPage().also { it.update(.5f, 20) } }
        mainClock.advanceTimeByFrame()
        val pixels = onRoot().captureToImage().toPixelMap()
        assertEquals(Color.Blue, pixels[pixels.width - 1 - edge, 10])
        assertEquals(Color.Green, pixels[edge, 10])
        runOnIdle { gesture.cancel() }
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(Color.Blue, onRoot().captureToImage().toPixelMap()[edge, 10])
    }

    @Test fun stalePageHandlerAfterClearCommitsPlainBackOnce() = runComposeUiTest {
        lateinit var captured: () -> PredictiveBackState<*>.Gesture
        val host = object : BackHost {
            @Composable override fun plain(enabled: Boolean, onBack: () -> Unit) {}
            @Composable override fun predictive(enabled: Boolean, start: () -> PredictiveBackState<*>.Gesture) {
                if (enabled) captured = start
            }
        }
        lateinit var stack: CollectionStack
        var pops = 0
        setContent {
            CompositionLocalProvider(LocalBackHost provides host) {
                val scope = rememberCoroutineScope()
                stack = remember { emptyPages(scope).apply { push(artist) } }
                val pages by stack.stack.collectAsState()
                val back = remember { PredictiveBackState<String>() }
                val sheet = rememberPlayerSheet(412.dp, 800.dp, remember { mutableStateOf(false) }, back)
                val motion = rememberNavigationMotion(sheet, back, PageRoute(Library, stack, pages), false)
                val holder = rememberSaveableStateHolder()
                AppScaffold(sheet, false, false, { pops++ }, true, player = {}, queue = {},
                    actions = remember { RecordedTrackActions().presenter }, navigation = motion, bottomBar = {},
                ) {
                    motion.Pages { route, _ -> holder.SaveableStateProvider(route.key) { Text(route.key) } }
                }
            }
        }
        runOnIdle { stack.clear() }
        val gesture = runOnIdle { captured().also { it.update(.1f, 20) } }
        onNodeWithText("Library").assertIsDisplayed()
        runOnIdle { gesture.commit(); gesture.commit() }
        assertEquals(1, pops)
    }

    @Test fun previewDuringTabFadeRevealsTheDestinationRoot() = runComposeUiTest {
        lateinit var motion: NavigationMotion
        lateinit var search: CollectionStack
        setContent {
            val scope = rememberCoroutineScope()
            search = remember { emptyPages(scope).apply { push(artist) } }
            motion = remember {
                NavigationMotion(PredictiveBackState(), scope, skinTokens(Skin.FOLIO), PageRoute(Home, emptyPages(scope)), false)
            }
            motion.Pages { route, _ ->
                val color = when {
                    route.tab == Home -> Color.Black
                    route.page == null -> Color.Green
                    else -> Color.Red
                }
                Box(Modifier.fillMaxSize().background(color))
            }
        }
        mainClock.autoAdvance = false
        runOnIdle { motion.show(PageRoute(Search, search)) }
        mainClock.advanceTimeBy(48)
        val gesture = runOnIdle { motion.previewPage().also { it.update(.1f, 20) } }
        mainClock.advanceTimeByFrame()
        val pixels = onRoot().captureToImage().toPixelMap()
        assertEquals(Color.Green, pixels[pixels.width / 20, 10])
        runOnIdle { gesture.commit() }
        mainClock.advanceTimeByFrame()
        assertEquals(Color.Green, onRoot().captureToImage().toPixelMap()[pixels.width / 20, 10])
        mainClock.autoAdvance = true
        waitForIdle()
        assertNull(search.top)
        assertEquals(Search, motion.current.tab)
        assertTrue(motion.settled)
    }

    @Test fun librarySearchDiscardsHiddenPageState() = runComposeUiTest {
        lateinit var navigator: CollectionNavigator
        lateinit var holder: SaveableStateHolder
        val visible = mutableStateOf(true)
        var initial = "original"
        setContent {
            val scope = rememberCoroutineScope()
            navigator = remember { CollectionNavigator(scope, testCollectionCatalog(Dispatchers.Unconfined)) }
            holder = rememberTabStateHolder()
            val route = remember { PageRoute(Library, navigator.stack(Library).apply { push(artist); push(album) }) }
            if (visible.value) {
                for (page in route.pages) {
                    holder.SaveableStateProvider(route.keyFor(page)) { Text(rememberSaveable { initial }) }
                }
            }
        }
        runOnIdle { visible.value = false }
        runOnIdle {
            navigator.focusLibrarySearch(holder) {}
            initial = "fresh"
            visible.value = true
        }
        onNodeWithText("original").assertDoesNotExist()
    }

    @Test fun firstBackProgressKeepsInterruptedPushOpacity() = runComposeUiTest {
        lateinit var motion: NavigationMotion
        lateinit var stack: CollectionStack
        setContent {
            val scope = rememberCoroutineScope()
            stack = remember { emptyPages(scope) }
            motion = remember {
                NavigationMotion(PredictiveBackState(), scope, skinTokens(Skin.FOLIO), PageRoute(Home, stack), false)
            }
            motion.Pages { route, _ ->
                if (route.page != null) Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }
        mainClock.autoAdvance = false
        runOnIdle { stack.push(artist); motion.show(PageRoute(Home, stack)) }
        mainClock.advanceTimeBy(80)
        fun opacity(): Float {
            val image = onRoot().captureToImage().toPixelMap()
            return image[image.width - 1, 10].alpha
        }
        val before = opacity()
        assertTrue(before > 0f && before < 1f)
        val gesture = runOnIdle { motion.previewPage().also { it.update(0f, 20) } }
        mainClock.advanceTimeByFrame()
        assertEquals(before, opacity())
        runOnIdle { gesture.cancel() }
        mainClock.autoAdvance = true
    }

    @Test fun openPageRetainsScrollAcrossTouchBreakpoint() = runComposeUiTest {
        val width = mutableStateOf(412.dp)
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val stack = remember {
                    val catalog = testCollectionCatalog(Dispatchers.Unconfined, localTracks = MutableStateFlow(localTracks(120)))
                    testCollectionStack(scope, catalog).apply { push(artist) }
                }
                val holder = rememberTabStateHolder()
                val actions = remember { RecordedTrackActions().presenter }
                Box(Modifier.width(width.value)) {
                    androidx.compose.runtime.key(width.value) {
                        PagesOverTab(stack, holder, Library.name, "Return", actions, { available }, emptyMap(),
                            { _, _, _ -> }, {}, route = PageRoute(Library, stack).takeIf { width.value < 840.dp }) {}
                    }
                }
            }
        }
        for ((index, next) in listOf(50 to 900.dp, 70 to 412.dp)) {
            onNode(hasScrollToIndexAction()).performScrollToIndex(index)
            val top = onNodeWithText("Song 0$index").getBoundsInRoot().top
            runOnIdle { width.value = next }
            assertEquals(top, onNodeWithText("Song 0$index").getBoundsInRoot().top)
        }
    }

    @Test fun interruptedPushAndRepeatedPagesKeepOneAccessibleListAndRestoreScroll() = runComposeUiTest {
        val tab = mutableStateOf(Library)
        lateinit var library: CollectionStack
        lateinit var search: CollectionStack
        lateinit var motion: NavigationMotion
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val catalog = remember { testCollectionCatalog(Dispatchers.Unconfined, localTracks = MutableStateFlow(localTracks(120))) }
                library = remember { testCollectionStack(scope, catalog) }
                search = remember { testCollectionStack(scope, catalog) }
                val stack = if (tab.value == Library) library else search
                val pages by androidx.compose.runtime.key(stack) { stack.stack.collectAsState() }
                val holder = rememberTabStateHolder()
                val back = remember { PredictiveBackState<String>() }
                val sheet = rememberPlayerSheet(412.dp, 800.dp, remember { mutableStateOf(false) }, back)
                motion = rememberNavigationMotion(sheet, back, PageRoute(tab.value, stack, pages), false)
                val actions = remember { RecordedTrackActions().presenter }
                motion.Pages { route, _ ->
                    PagesOverTab(if (route.tab == Library) library else search, holder, route.tab.name, "Return",
                        actions, { available }, emptyMap(), { _, _, _ -> }, {}, route = route,
                    ) {
                        LazyColumn(Modifier.fillMaxSize()) { items(200) { Text("Root $it") } }
                    }
                }
            }
        }
        val list = hasScrollToIndexAction()
        onNode(list).performScrollToIndex(80)
        val top = onNodeWithText("Root 80").getBoundsInRoot().top
        mainClock.autoAdvance = false
        runOnIdle { library.push(artist) }
        mainClock.advanceTimeBy(80)
        val interrupted = runOnIdle { motion.previewPage().also { it.update(.3f, 20) } }
        mainClock.advanceTimeByFrame()
        onAllNodes(list).assertCountEquals(1)
        runOnIdle { interrupted.cancel() }
        mainClock.autoAdvance = true
        onNode(list).performScrollToIndex(50)
        val artistTop = onNodeWithText("Song 050").getBoundsInRoot().top
        runOnIdle { library.push(album) }
        waitForIdle()
        runOnIdle { motion.previewPage().commit() }
        assertEquals(artistTop, onNodeWithText("Song 050").getBoundsInRoot().top)
        runOnIdle { search.push(artist); tab.value = Search }
        onNodeWithText("Song 000").assertIsDisplayed()
        runOnIdle { tab.value = Library }
        assertEquals(artistTop, onNodeWithText("Song 050").getBoundsInRoot().top)
        runOnIdle { motion.previewPage().commit() }
        assertEquals(top, onNodeWithText("Root 80").getBoundsInRoot().top)
    }

    @Test fun searchFocusIsConsumedOnceAfterEntryAndNeverByBackOrReselection() = runComposeUiTest {
        lateinit var tabs: TabActions
        lateinit var motion: NavigationMotion
        lateinit var stack: CollectionStack
        var requests = 0
        val tab = mutableStateOf(Home)
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                tabs = remember { TabActions(scope) }
                stack = remember { emptyPages(scope) }
                val pages by stack.stack.collectAsState()
                val back = remember { PredictiveBackState<String>() }
                val sheet = rememberPlayerSheet(412.dp, 800.dp, remember { mutableStateOf(false) }, back)
                motion = rememberNavigationMotion(sheet, back, PageRoute(tab.value, stack, pages), false)
                val presenter = remember {
                    SearchPresenter(MutableStateFlow(AppSettings()), MutableStateFlow(ProviderState.AVAILABLE),
                        MutableStateFlow(ProviderState.NOT_CONFIGURED), MutableStateFlow(emptyMap()),
                        { error("No query") }, { available }, scope)
                }
                val actions = remember { RecordedTrackActions().presenter }
                motion.Pages { route, active ->
                    if (route.tab == Search && route.page == null) {
                        SearchScreen(presenter, { _, _ -> }, { _, _, _ -> }, actions, stack, hosted = true,
                            requestFocus = active && motion.settled && tabs.focusSearch,
                            onFocused = { requests++; tabs.focusSearch = false })
                    } else Text("Other")
                }
            }
        }
        mainClock.autoAdvance = false
        runOnIdle { tabs.select(Search, Home, stack, true); tab.value = Search }
        mainClock.advanceTimeBy(64)
        assertEquals(0, requests)
        mainClock.autoAdvance = true
        onNode(hasSetTextAction()).assertIsFocused()
        runOnIdle { stack.push(artist) }
        waitForIdle()
        val gesture = runOnIdle { motion.previewPage().also { it.update(.5f, 50) } }
        runOnIdle { gesture.cancel() }
        runOnIdle { motion.previewPage().commit() }
        onNode(hasSetTextAction()).assertIsNotFocused()
        runOnIdle { tabs.select(Search, Search, stack, true) }
        waitForIdle()
        assertEquals(1, requests)
    }
}
