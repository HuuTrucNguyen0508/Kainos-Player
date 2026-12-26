package com.universalmusic.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import com.universalmusic.player.ui.components.LocalTideCoverLayer
import com.universalmusic.player.ui.components.TideCoverLayer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import com.universalmusic.player.ui.components.TideStatus
import com.universalmusic.player.ui.components.LocalPlayingId
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import coil3.compose.LocalPlatformContext
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.app.UiRequest
import com.universalmusic.player.app.ensureAppContainer
import com.universalmusic.player.data.settings.NowPlayingDock
import com.universalmusic.player.domain.failure.AppFailure
import com.universalmusic.player.domain.failure.AppFailures
import com.universalmusic.player.domain.failure.shown
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.HandoffNotice
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.platform.openUrl
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.ui.components.ArtworkImage
import com.universalmusic.player.ui.components.FrostGround
import com.universalmusic.player.ui.components.KainosRail
import com.universalmusic.player.ui.components.KainosTabBar
import com.universalmusic.player.ui.components.MiniPlayerBar
import com.universalmusic.player.ui.components.NyxGround
import com.universalmusic.player.ui.components.NyxPane
import com.universalmusic.player.ui.components.SkinPane
import com.universalmusic.player.ui.components.StillwaterGround
import com.universalmusic.player.ui.theme.GroundStyle
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.components.isNyx
import com.universalmusic.player.ui.components.rememberAlbumLight
import com.universalmusic.player.ui.components.warmQueueArtwork
import com.universalmusic.player.ui.navigation.AppDestination
import com.universalmusic.player.ui.screens.CollectionCatalog
import com.universalmusic.player.ui.screens.CollectionNavigator
import com.universalmusic.player.ui.screens.CollectionRef
import com.universalmusic.player.ui.screens.HomeScreen
import com.universalmusic.player.ui.screens.LocalRadioBindings
import com.universalmusic.player.ui.screens.RadioBindings
import com.universalmusic.player.ui.screens.RewindPresenter
import com.universalmusic.player.ui.screens.LibraryPresenter
import com.universalmusic.player.ui.screens.LibraryScreen
import com.universalmusic.player.ui.screens.LocalTrackActions
import com.universalmusic.player.ui.screens.NowPlayingScreen
import com.universalmusic.player.ui.screens.PagesOverTab
import com.universalmusic.player.ui.screens.QueueScreen
import com.universalmusic.player.ui.screens.SearchPresenter
import com.universalmusic.player.ui.screens.SearchScreen
import com.universalmusic.player.ui.screens.SettingsScreen
import com.universalmusic.player.ui.screens.rememberSettingsSection
import com.universalmusic.player.ui.screens.SettingsTarget
import com.universalmusic.player.ui.screens.TrackActionsPresenter
import com.universalmusic.player.ui.screens.knownDurationMs
import com.universalmusic.player.ui.screens.playbackProgress
import com.universalmusic.player.ui.screens.rememberTabStateHolder
import com.universalmusic.player.ui.theme.AccentSlot
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalNyxSpacing
import com.universalmusic.player.ui.theme.LocalSkinTokens
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun UniversalMusicApp(container: AppContainer = ensureAppContainer(), onStatusBarDark: (Boolean) -> Unit = {}) {
    val settings by container.settings.collectAsState()
    KainosTheme(settings) {
        val scope = rememberCoroutineScope()
        val radio = remember(container) {
            RadioBindings(
                station = container.player.station,
                startStation = container::startStation,
                setStationDials = container::setStationDials,
                waveformOf = container::waveformOf,
                listeningSittings = container::pastSittings,
                loadPaused = { tracks -> container.player.loadPaused(tracks) },
                rewind = RewindPresenter(container.listeningHistory.history, container::pastSittings, scope),
            )
        }
        CompositionLocalProvider(
            LocalTextInputFocus provides container::setTextInputFocused,
            LocalRadioBindings provides radio,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val android = platformLabel() == "Android"
                AppContent(
                    container = container,
                    layoutBand = playerLayoutBand(maxWidth, android),
                    android = android,
                    windowWidth = maxWidth,
                    compactPlayer = settings.compactMode,
                    dockSetting = settings.nowPlayingDock,
                    portrait = desktopPortrait(maxWidth, maxHeight),
                    windowHeight = maxHeight,
                    onStatusBarDark = onStatusBarDark,
                )
            }
        }
    }
}

@Composable
private fun AppContent(
    container: AppContainer,
    layoutBand: DesktopLayoutBand,
    android: Boolean,
    windowWidth: Dp,
    compactPlayer: Boolean,
    dockSetting: NowPlayingDock,
    portrait: Boolean = false,
    windowHeight: Dp = Dp.Unspecified,
    onStatusBarDark: (Boolean) -> Unit,
) {
    val desktop = layoutBand != DesktopLayoutBand.Narrow
    val wide = layoutBand.isWide
    val ultraWide = layoutBand == DesktopLayoutBand.UltraWide
    val floating = LocalSkinTokens.current.ground == GroundStyle.WALLPAPER
    val sheetGap = if (floating) DesktopSheetGap else 0.dp
    val seamWidth = if (floating) DesktopSheetGap else 1.dp
    val nyx = isNyx()
    val nyxSpacing = LocalNyxSpacing.current
    val dock = resolveDockEdge(dockSetting, portrait)
    val dockDrag = remember { DockDragState() }

    var destinationName by rememberSaveable { mutableStateOf(AppDestination.Home.name) }
    var tabBackStackNames by rememberSaveable { mutableStateOf(listOf<String>()) }
    // A step back inside the open screen (Library's folder trail), taken after overlays and before tab history.
    var screenBack by remember { mutableStateOf<(() -> Unit)?>(null) }
    val playerOpen = rememberSaveable { mutableStateOf(false) }
    var showNowPlaying by playerOpen
    val predictiveBack = remember { PredictiveBackState<String>() }
    val sheet = if (android && !desktop) rememberPlayerSheet(windowWidth, windowHeight, playerOpen, predictiveBack) else null
    fun setPlayerOpen(open: Boolean) {
        if (sheet == null) showNowPlaying = open else sheet.settle(open)
    }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    // The ultrawide Queue column's toggle for this session; null until the listener uses it.
    var queueColumnChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var settingsTarget by remember { mutableStateOf<SettingsTarget?>(null) }
    // Changing the desktop skin replaces the pane around Settings. Keep the current section above it.
    val desktopSection = if (android) null else rememberSettingsSection(settingsTarget)
    var nowPlayingPaneExpanded by rememberNowPlayingPaneExpanded(compactPlayer)
    var nowPlayingPaneWidthDp by rememberSaveable {
        mutableFloatStateOf(DesktopNowPlayingPaneDefaultWidth.value)
    }
    // Follows the window's height until the seam is dragged; NaN means "not dragged yet".
    var nowPlayingBandDraggedDp by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    val nowPlayingBandHeight = when {
        !windowHeight.isSpecified -> 360.dp
        nowPlayingBandDraggedDp.isNaN() -> defaultNowPlayingBandHeight(windowHeight)
        else -> clampNowPlayingBandHeight(nowPlayingBandDraggedDp.dp, windowHeight)
    }
    val destination = remember(destinationName) {
        runCatching { AppDestination.valueOf(destinationName) }.getOrDefault(AppDestination.Home)
    }
    val tabStateHolder = rememberTabStateHolder()
    val searchScope = rememberCoroutineScope()
    val searchPresenter = remember(container) { SearchPresenter.from(container, searchScope) }
    val libraryPresenter = remember(container) { LibraryPresenter.from(container, searchScope) }
    val collections = remember(container) { CollectionNavigator(searchScope, CollectionCatalog.from(container)) }
    // The menu lives as long as the app; these follow the scaffold's current state.
    val menuRoutes = remember { MenuRoutes() }
    val trackActions = remember(container) {
        TrackActionsPresenter.from(
            container,
            openCollection = { menuRoutes.open(it) },
            startStation = { seeds, title -> menuRoutes.radio(seeds, title) },
        )
    }
    LaunchedEffect(container, trackActions) {
        container.stationsWithoutSongs.collect(trackActions::stationFoundNothing)
    }
    val stack = collections.stack(destination)
    val currentPages by key(stack) { stack.stack.collectAsState() }
    val focus = LocalFocusManager.current
    val tabs = remember { TabActions(searchScope) }
    val navigation = sheet?.let {
        rememberNavigationMotion(it, predictiveBack, PageRoute(destination, stack, currentPages), showQueue)
    }
    LaunchedEffect(currentPages.lastOrNull()) {
        if (currentPages.isNotEmpty()) tabs.focusSearch = false
    }
    val downloads by container.heartedAudio.downloads.collectAsState()
    val currentTrack by playbackChromeTrack(container.player.nowPlaying)
    val queue by container.player.queueState.collectAsState()
    LaunchedEffect(sheet, currentTrack != null) {
        if (currentTrack == null) sheet?.mini = null
    }
    val appReady by container.ready.collectAsState()
    val recentlyPlayed by container.library.recentlyPlayed.collectAsState()
    val remote by container.remoteControl.state.collectAsState()
    val nothingEverPlayed = appReady && recentlyPlayed.isEmpty() && currentTrack == null
    val queueColumnOpen = queueColumnShown(layoutBand, queueColumnChoice, nothingEverPlayed)
    val imageContext = LocalPlatformContext.current
    LaunchedEffect(queue, imageContext) {
        container.player.nowPlaying.map { it.isPlaying }.distinctUntilChanged().collectLatest { playing ->
            if (!playing) return@collectLatest
            delay(1_200)
            val neighbours = listOfNotNull(queue.history.lastOrNull(), queue.upcoming.firstOrNull())
            for (item in neighbours) {
                if (item.track.sources.any { it.provider != ProviderId.LOCAL && it.provider != ProviderId.YOUTUBE_MUSIC }) continue
                try {
                    val art = item.track.artwork ?: container.local.resolveEmbeddedArtwork(item.track)
                    if (art != null) warmQueueArtwork(imageContext, art)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A cover failure must not affect transport; normal display can retry later.
                }
            }
        }
    }
    val station by container.player.station.collectAsState()
    val canSkipNext = run {
        station
        queue.shuffle
        queue.repeat
        queue.items.size
        queue.currentIndex
        container.player.canSkipNext()
    }

    // Side pane vs overlay: crossing the narrow breakpoint must not cover the content pane
    // or wipe tab SaveableState. Collapse overlays when entering narrow; expand the side
    // pane when entering desktop if the user just opened Now Playing from play.
    var previousBand by rememberSaveable { mutableStateOf(layoutBand) }
    LaunchedEffect(layoutBand) {
        val wasNarrow = previousBand == DesktopLayoutBand.Narrow
        val isNarrow = layoutBand == DesktopLayoutBand.Narrow
        when {
            !wasNarrow && isNarrow && !android -> {
                setPlayerOpen(false)
                showQueue = false
            }
            wasNarrow && !isNarrow -> {
                if (showNowPlaying) {
                    nowPlayingPaneExpanded = true
                }
            }
        }
        // An open Queue carries into the ultrawide column instead of showing in two places.
        if (layoutBand == DesktopLayoutBand.UltraWide && showQueue) {
            queueColumnChoice = true
            showQueue = false
        }
        previousBand = layoutBand
    }

    // On ultrawide windows Queue is a column of the frame; on wide windows it sits beside content; on
    // standard width it takes the side pane's place. A player docked as a band keeps its band, so
    // there Queue shows in the content instead.
    val showWideQueueColumn = desktop && showQueue && wide && !ultraWide
    val queueReplacesSidePane = desktop && showQueue && !wide && dock.isSide
    val queueInContent = desktop && showQueue && !wide && !dock.isSide
    val playerPaneShown = desktop && !queueReplacesSidePane && nowPlayingPaneShown(nowPlayingPaneExpanded, nothingEverPlayed, remote.available, showNowPlaying)
    val showSideNowPlaying = playerPaneShown && dock.isSide
    val showBandNowPlaying = playerPaneShown && !dock.isSide
    val showDesktopMiniBar = desktop &&
        currentTrack != null &&
        !playerPaneShown &&
        !queueReplacesSidePane

    fun dismissOverlayStack(): Boolean = when {
        showQueue -> {
            showQueue = false
            true
        }
        !desktop && showNowPlaying -> {
            setPlayerOpen(false)
            true
        }
        desktop && nowPlayingPaneExpanded && (compactPlayer || showNowPlaying) -> {
            nowPlayingPaneExpanded = false
            setPlayerOpen(false)
            true
        }
        else -> false
    }

    /** The player's queue button: opens the overlay, or toggles the ultrawide column. */
    fun openQueue() {
        tabs.focusSearch = false
        navigation?.invalidate()
        sheet?.settle(showNowPlaying)
        if (ultraWide) queueColumnChoice = !queueColumnOpen else showQueue = true
    }

    fun selectTab(next: AppDestination, bottomTap: Boolean) {
        navigation?.invalidate()
        if (!desktop) {
            setPlayerOpen(false)
            showQueue = false
        }
        if (bottomTap) focus.clearFocus(force = true)
        tabs.select(next, destination, collections.stack(next), bottomTap)
        if (next == destination) return
        if (next == AppDestination.Home) {
            // Home is the root: clear history so the next back can leave the app.
            tabBackStackNames = emptyList()
            destinationName = AppDestination.Home.name
            return
        }
        tabBackStackNames = tabBackStackNames + destinationName
        destinationName = next.name
    }

    fun navigateToTab(next: AppDestination) = selectTab(next, bottomTap = false)

    fun handleSystemBack(): Boolean {
        navigation?.invalidate()
        tabs.focusSearch = false
        if (dockDrag.cancel()) return true
        if (dismissOverlayStack()) return true
        if (collections.stack(destination).back()) return true
        screenBack?.let { back ->
            back()
            return true
        }
        if (tabBackStackNames.isNotEmpty()) {
            destinationName = tabBackStackNames.last()
            tabBackStackNames = tabBackStackNames.dropLast(1)
            return true
        }
        return false
    }

    fun dockPlayer(edge: DockEdge) {
        searchScope.launch { container.updateSettings { it.copy(nowPlayingDock = edge.setting) } }
    }

    fun openSettings(target: SettingsTarget) {
        settingsTarget = target
        navigateToTab(AppDestination.Settings)
    }

    fun openNowPlaying() {
        navigation?.invalidate()
        tabs.focusSearch = false
        if (desktop) {
            nowPlayingPaneExpanded = true
            setPlayerOpen(true)
            if (!wide) showQueue = false
        } else {
            showQueue = false
            setPlayerOpen(true)
        }
    }

    fun playTracks(tracks: List<Track>, startIndex: Int = 0, offlineOnly: Boolean = false) {
        if (tracks.isEmpty()) return
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        container.library.recordPlay(tracks[index])
        container.playTracks(tracks, startIndex = index, offlineOnly = offlineOnly)
        openNowPlaying()
    }

    /** Turns shuffle on first, so the fresh order starts from a random song of [tracks]. */
    fun shuffleTracks(tracks: List<Track>, offlineOnly: Boolean = false) {
        if (tracks.isEmpty()) return
        if (!container.player.queueState.value.shuffle) container.player.toggleShuffle()
        playTracks(tracks, Random.nextInt(tracks.size), offlineOnly = offlineOnly)
    }

    fun playSearchTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        container.library.recordPlay(tracks[index])
        container.playSearchResults(tracks, startIndex = index)
        openNowPlaying()
    }

    /**
     * An album, artist or playlist page over the current tab. On a phone the player and queue
     * close so the page is what shows; the desktop pane stays beside it.
     */
    fun openCollection(ref: CollectionRef) {
        navigation?.invalidate()
        tabs.focusSearch = false
        if (!desktop) {
            setPlayerOpen(false)
            showQueue = false
        } else if (queueInContent) {
            showQueue = false
        }
        collections.stack(destination).push(ref)
    }

    fun startRadio(seeds: List<Track>, title: String?): Boolean {
        val started = container.startStation(seeds, title)
        if (started) {
            container.library.recordPlay(seeds.first())
            openNowPlaying()
        }
        return started
    }
    menuRoutes.open = ::openCollection
    menuRoutes.radio = ::startRadio

    /** Play or Shuffle on a collection page; Shuffle starts on a random song of a fresh order. */
    fun playPlaylist(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        if (shuffle && !container.player.queueState.value.shuffle) container.player.toggleShuffle()
        playTracks(tracks, if (shuffle) Random.nextInt(tracks.size) else startIndex)
    }

    // Queue → Now Playing → open page → previous tab → … → Home. At root Home, let the system leave the app.
    val canGoBack = currentPages.isNotEmpty() || (desktop && nowPlayingPaneExpanded && compactPlayer) ||
        screenBack != null || tabBackStackNames.isNotEmpty()

    // The arrival mark belongs to one visit; leaving Settings lets the same spot be opened again.
    LaunchedEffect(destination) {
        if (destination != AppDestination.Settings) settingsTarget = null
    }

    val handleUiRequest by rememberUpdatedState<(UiRequest) -> Unit> { request ->
        when (request) {
            UiRequest.FOCUS_SEARCH -> navigateToTab(AppDestination.Search)
            UiRequest.TOGGLE_QUEUE -> if (showQueue) showQueue = false else openQueue()
            UiRequest.DISMISS_OVERLAY -> handleSystemBack()
            UiRequest.OPEN_NOW_PLAYING -> openNowPlaying()
            UiRequest.FOCUS_LIBRARY_SEARCH -> {
                showQueue = false
                collections.focusLibrarySearch(tabStateHolder, ::navigateToTab)
            }
        }
    }
    LaunchedEffect(container) {
        container.uiRequests.collect { request -> handleUiRequest(request) }
    }

    // The cover's light goes with the player while it is carried; the scheme accent when nothing plays.
    val carriedLight = if (desktop) rememberAlbumLight(currentTrack?.artwork?.url).value else MaterialTheme.colorScheme.primary
    val tide = LocalSkinTokens.current.skin == Skin.TIDELIGHT
    val artworkStatus = tide && !showQueue && (showNowPlaying ||
        if (currentPages.isEmpty()) destination == AppDestination.Home
        else currentPages.last().ref !is CollectionRef.History)
    val darkStatus = artworkStatus || LocalKainosPalette.current.isDark
    SideEffect { onStatusBarDark(darkStatus) }
    val coverLayer = remember(sheet) {
        derivedStateOf {
            when {
                sheet == null || !sheet.visible -> TideCoverLayer.Page
                sheet.fraction >= 1f -> TideCoverLayer.Player
                else -> TideCoverLayer.Dragging
            }
        }
    }
    CompositionLocalProvider(LocalTrackActions provides trackActions,
        LocalTideCoverLayer provides coverLayer,
        LocalPlayingId provides if (tide) currentTrack?.canonicalId else null) {
    DockDropHost(
        drag = dockDrag,
        current = dock,
        sidePaneWidth = nowPlayingPaneWidthDp.dp.coerceIn(DesktopNowPlayingPaneMinWidth, DesktopNowPlayingPaneMaxWidth),
        bandHeight = nowPlayingBandHeight,
        light = carriedLight,
        carry = if (!desktop) null else { { DockCarryBody(currentTrack) } },
        queueWidth = if (desktop && queueColumnOpen) DesktopQueueColumnWidth + seamWidth else 0.dp,
        railInset = if (desktop) (if (nyx) nyxSpacing.cell * 16 + 1.dp else 88.dp + seamWidth) else 0.dp,
        frameInset = sheetGap,
    ) {
    SkinGroundHost {
    AppScaffold(
        sheet = sheet,
        queueOpen = showQueue,
        navigation = navigation,
        playerOpen = showNowPlaying,
        onBack = { handleSystemBack() },
        canGoBack = canGoBack,
        player = { NowPlayingScreen(container, onOpenQueue = ::openQueue, onClose = { setPlayerOpen(false) }) },
        queue = { QueueScreen(container, visible = navigation?.queueVisible != false, fullScreen = true) { showQueue = false } },
        actions = trackActions,
        contentInsets = if (sheet == null && !desktop && showNowPlaying && !showQueue) {
            WindowInsets(0, 0, 0, 0)
        } else ScaffoldDefaults.contentWindowInsets,
        bottomBar = {
            if (sheet != null || (!desktop && !showNowPlaying && !showQueue)) {
                PlayerBottomBar(sheet, currentTrack != null, destination, { selectTab(it, bottomTap = sheet != null) }) {
                    currentTrack?.let { track ->
                        DesktopMiniPlayer(
                            player = container.player,
                            sheet = sheet,
                            track = track,
                            canSkipNext = { canSkipNext },
                            onOpen = { openNowPlaying() },
                        )
                    }
                }
            }
        },
    ) { padding ->
        val hidePlayer = {
            nowPlayingPaneExpanded = false
            setPlayerOpen(false)
        }
        DockedFrame(
            dock = dock,
            layoutBand = layoutBand,
            portrait = portrait,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(sheetGap),
            rail = if (!desktop) null else {
                {
                    KainosRail(
                        selected = destination,
                        onSelect = ::navigateToTab,
                        footer = {
                            if (!playerPaneShown && nowPlayingPaneShown(true, nothingEverPlayed, remote.available, showNowPlaying)) {
                                IconButton(onClick = { openNowPlaying() }) {
                                    Icon(dock.opensToward(), contentDescription = "Show now playing")
                                }
                            }
                        },
                    )
                }
            },
            sidePane = when {
                queueReplacesSidePane -> { { QueueScreen(container, dense = desktop) { showQueue = false } } }
                showSideNowPlaying -> {
                    {
                        Column(Modifier.fillMaxSize()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 4.dp, end = 4.dp, top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = hidePlayer) {
                                    Icon(dock.closesToward(), contentDescription = "Hide now playing")
                                }
                                DockGrip(dockDrag, dock, ::dockPlayer, Modifier.weight(1f)) {
                                    Text(
                                        "Now playing",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                NowPlayingScreen(
                                    container,
                                    onOpenQueue = ::openQueue,
                                    compact = true,
                                )
                            }
                        }
                    }
                }
                else -> null
            },
            sidePaneWidth = nowPlayingPaneWidthDp.dp.coerceIn(DesktopNowPlayingPaneMinWidth, DesktopNowPlayingPaneMaxWidth),
            onGrowSidePane = if (queueReplacesSidePane) null else { delta ->
                nowPlayingPaneWidthDp = (nowPlayingPaneWidthDp + delta.value)
                    .coerceIn(DesktopNowPlayingPaneMinWidth.value, DesktopNowPlayingPaneMaxWidth.value)
            },
            band = if (!showBandNowPlaying) null else {
                {
                    // The player spans the window, the cover beside its controls.
                    Box(Modifier.fillMaxSize()) {
                        NowPlayingScreen(
                            container,
                            onOpenQueue = ::openQueue,
                            onClose = hidePlayer,
                            compact = true,
                            band = true,
                            closeIcon = dock.closesToward(),
                        )
                        DockGrip(dockDrag, dock, ::dockPlayer, Modifier.align(Alignment.TopCenter))
                    }
                }
            },
            bandHeight = nowPlayingBandHeight,
            onGrowBand = { delta ->
                nowPlayingBandDraggedDp = clampNowPlayingBandHeight(nowPlayingBandHeight + delta, windowHeight).value
            },
            notices = {
                FailureBar(container.failures)
                HandoffNoticeBar(container)
            },
            queueColumn = if (!desktop || !queueColumnOpen) null else {
                { QueueScreen(container, dense = desktop) { queueColumnChoice = false } }
            },
            footer = {
                // Rises from the bottom edge as the pane folds away, and sinks back when it returns.
                AnimatedVisibility(
                    visible = showDesktopMiniBar,
                    enter = expandVertically(dockSlotSpec(), expandFrom = Alignment.Bottom) + fadeIn(dockFadeSpec()),
                    exit = shrinkVertically(dockSlotSpec(), shrinkTowards = Alignment.Bottom) + fadeOut(dockFadeSpec()),
                ) {
                    Column {
                        if (floating) Spacer(Modifier.height(sheetGap))
                        currentTrack?.let { track ->
                            DesktopMiniPlayer(
                                player = container.player,
                                track = track,
                                canSkipNext = { canSkipNext },
                                onOpen = { openNowPlaying() },
                            )
                        }
                    }
                }
            },
        ) {
            // Main content: tabs stay composed across resize and dock moves so Library scroll survives.
            SheetOrPlain(Modifier.weight(1f).fillMaxSize()) {
                val render: @Composable (PageRoute, Boolean) -> Unit = { route, active ->
                    val tab = route.tab
                    val mainBody: @Composable () -> Unit = {
                        when {
                            sheet == null && showQueue && (!desktop || queueInContent) -> QueueScreen(container, dense = desktop) { showQueue = false }
                            sheet == null && showNowPlaying && !desktop -> NowPlayingScreen(
                                container,
                                onOpenQueue = { showQueue = true },
                                onClose = { setPlayerOpen(false) },
                            )
                            // Search places its pages itself, beside its results on wide windows.
                            else -> PagesOverTab(
                                stack = route.stack,
                                holder = tabStateHolder,
                                tabKey = tab.name,
                                rootBackLabel = if (tab == AppDestination.Search) "Back to search results" else "Back to ${tab.label}",
                                trackActions = trackActions,
                                availability = container::trackAvailability,
                                downloads = downloads,
                                onPlay = ::playPlaylist,
                                openLink = ::openUrl,
                                enabled = navigation != null || tab != AppDestination.Search,
                                route = route.takeIf { navigation != null },
                            ) {
                                when (tab) {
                                    AppDestination.Home -> HomeScreen(
                                        container,
                                        onPlayTracks = ::playTracks,
                                        onOpenNowPlaying = { openNowPlaying() },
                                        onOpenSettings = ::openSettings,
                                        onOpenSearch = { navigateToTab(AppDestination.Search) },
                                        onOpenLibrary = { navigateToTab(AppDestination.Library) },
                                        trackActions = trackActions,
                                        // The docked pane already shows the session, so Home skips its session card.
                                        playerPaneVisible = playerPaneShown,
                                    )
                                    AppDestination.Search -> SearchScreen(
                                        presenter = searchPresenter,
                                        onPlayTrackInList = ::playSearchTracks,
                                        onPlayPlaylist = ::playPlaylist,
                                        trackActions = trackActions,
                                        pages = collections.stack(AppDestination.Search),
                                        hosted = navigation != null,
                                        requestFocus = navigation == null ||
                                            (active && navigation.settled && tabs.focusSearch && !showNowPlaying),
                                        onFocused = { tabs.focusSearch = false },
                                        onOpenSettings = ::openSettings,
                                    )
                                    AppDestination.Library -> {
                                        LibraryScreen(
                                            container.libraryTypeAhead,
                                            container::consumeLibraryTypeAhead,
                                            libraryPresenter,
                                            ::playTracks,
                                            trackActions,
                                            onPlayOffline = { tracks, index -> playTracks(tracks, index, offlineOnly = true) },
                                            onShuffleTracks = { shuffleTracks(it) },
                                            onShuffleOffline = { shuffleTracks(it, offlineOnly = true) },
                                            onInnerBack = { screenBack = it },
                                            onOpenCollection = ::openCollection,
                                            playingTrackId = currentTrack?.canonicalId,
                                            shortWindow = sheet?.shortWindow == true,
                                        )
                                    }
                                    AppDestination.Settings -> SettingsScreen(container, settingsTarget, desktopSection)
                                }
                            }
                        }
                    }
                    val slab = nyx && (
                        (sheet == null && showQueue && (!desktop || queueInContent)) ||
                            (sheet == null && showNowPlaying && !desktop) ||
                            route.page != null || (tab != AppDestination.Library && tab != AppDestination.Home)
                        )
                    CompositionLocalProvider(LocalTabActions provides tabs.takeIf { active && navigation != null }) {
                        if (slab) {
                            NyxPane(Modifier.fillMaxSize(), over = false) { mainBody() }
                        } else {
                            mainBody()
                        }
                    }
                }
                if (navigation != null) navigation.Pages(render) else render(PageRoute(destination, stack, currentPages), true)
                // Overlays the list instead of pushing it, so rapid row actions never shift rows.
                if (sheet == null) TrackActionNoticeBar(trackActions, Modifier.align(Alignment.BottomCenter))
            }

            if (showWideQueueColumn) {
                PaneSeam()
                SkinPane(
                    Modifier
                        .width(DesktopQueueBesideWidth)
                        .fillMaxHeight(),
                ) {
                    QueueScreen(container, dense = desktop) { showQueue = false }
                }
            }
        }
    }
    }
    }
    }
    if (artworkStatus) Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing).background(TideStatus))
}

@Composable
internal fun rememberPlayerSheet(
    width: Dp,
    height: Dp,
    playerOpen: MutableState<Boolean>,
    back: PredictiveBackState<String> = remember { PredictiveBackState() },
): PlayerSheetState {
    val scope = rememberCoroutineScope()
    val tokens = LocalSkinTokens.current
    val pixels = with(LocalDensity.current) { height.toPx().coerceAtLeast(1f) }
    val safeTop = WindowInsets.safeDrawing.getTop(LocalDensity.current)
    val bar = remember(width, pixels) { PlayerBarMeasurements() }
    val sheet = remember(width, height, pixels, tokens, safeTop, back) {
        PlayerSheetState(
            pixels, playerOpen, scope, tokens, back, safeTop, bar,
            shortWindow = width >= DesktopNarrowMaxWidth && height < 600.dp,
        )
    }
    DisposableEffect(sheet) { onDispose { sheet.dispose() } }
    return sheet
}

internal fun CollectionNavigator.focusLibrarySearch(holder: SaveableStateHolder, navigate: (AppDestination) -> Unit) {
    // A hidden tab has no mounted page to clean up its state on disposal.
    val library = PageRoute(AppDestination.Library, stack(AppDestination.Library))
    library.pages.forEach { holder.removeState(library.keyFor(it)) }
    focusLibrarySearch(navigate)
}

@Composable
internal fun AppScaffold(
    sheet: PlayerSheetState?,
    queueOpen: Boolean,
    playerOpen: Boolean,
    onBack: () -> Unit,
    canGoBack: Boolean,
    player: @Composable () -> Unit,
    queue: @Composable () -> Unit,
    actions: TrackActionsPresenter,
    navigation: NavigationMotion? = null,
    contentInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    bottomBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val previewPlayer = sheet != null && playerOpen && !queueOpen
    val previewQueue = navigation != null && queueOpen
    val previewPage = navigation?.current?.page != null && !playerOpen && !queueOpen
    val preview = previewPlayer || previewQueue || previewPage
    PlatformBackHandler(!preview && (queueOpen || playerOpen || canGoBack), onBack)
    if (sheet != null) {
        PlatformPredictiveBackHandler(enabled = preview) {
            when {
                previewQueue -> checkNotNull(navigation).previewQueue(onBack)
                previewPage -> checkNotNull(navigation).previewPage(onBack)
                else -> sheet.preview()
            }
        }
    }
    val overlay = navigation?.queueVisible == true
    val focus = LocalFocusManager.current
    LaunchedEffect(queueOpen, navigation) { if (queueOpen && navigation != null) focus.clearFocus(force = true) }
    Box(Modifier.fillMaxSize()) {
        // Frost and Nyx are translucent. Keep the origin visible only where Queue has uncovered it.
        val origin = if (!overlay || navigation == null) Modifier else Modifier.clipBehindSlide { navigation.queuePosition }
        // Keep drawing the departing pane, but hand input back as soon as dismissal starts.
        val originActive = navigation == null || !queueOpen
        NavigationLayer(originActive, origin) {
            PlayerLayers(sheet, queueOpen && navigation == null, player, queue, notice = {
                if (!overlay) TrackActionNoticeBar(actions, Modifier.align(Alignment.BottomCenter).safeDrawingPadding())
            }) { modifier ->
                CompositionLocalProvider(LocalBackEnabled provides (originActive && LocalBackEnabled.current)) {
                    Scaffold(
                        modifier = modifier,
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        contentWindowInsets = contentInsets,
                        bottomBar = bottomBar,
                        content = content,
                    )
                }
            }
        }
        // Only keep Queue after the listener visits it, and only for this player session.
        var visitedQueue by remember(navigation, playerOpen) { mutableStateOf(false) }
        if (playerOpen && overlay) SideEffect { visitedQueue = true }
        if (navigation != null && (overlay || visitedQueue)) {
            val direction = LocalLayoutDirection.current
            NavigationLayer(
                active = queueOpen && overlay,
                modifier = Modifier.graphicsLayer { translationX = slideOffset(navigation.queuePosition, direction) },
                placed = overlay,
            ) {
                SkinPane(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().queueInsets()) { queue() }
                }
            }
            if (overlay) TrackActionNoticeBar(actions, Modifier.align(Alignment.BottomCenter).safeDrawingPadding())
        }
    }
}

@Composable
internal fun PlayerBottomBar(
    sheet: PlayerSheetState?,
    hasTrack: Boolean,
    destination: AppDestination,
    onSelect: (AppDestination) -> Unit,
    navigationBars: WindowInsets = WindowInsets.navigationBars,
    mini: @Composable () -> Unit,
) {
    val bar = if (LocalSkinTokens.current.skin == Skin.TIDELIGHT) {
        Modifier.slideBar(sheet).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    } else Modifier.slideBar(sheet)
    if (sheet?.shortWindow != true) {
        Column(bar) {
            mini()
            KainosTabBar(destination, onSelect)
        }
        return
    }
    Row(
        bar.windowInsetsPadding(navigationBars).consumeWindowInsets(navigationBars),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasTrack) Box(Modifier.weight(1f)) { mini() }
        KainosTabBar(destination, onSelect, Modifier.weight(1f))
    }
}

/** The arrow on the rail that opens the player points the way the pane slides in from its edge. */
private fun DockEdge.opensToward(): ImageVector = when (this) {
    DockEdge.LEFT -> Icons.AutoMirrored.Filled.KeyboardArrowRight
    DockEdge.RIGHT -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
    DockEdge.TOP -> Icons.Default.KeyboardArrowDown
    DockEdge.BOTTOM -> Icons.Default.KeyboardArrowUp
}

/** The pane's own hide arrow points back at its edge. */
private fun DockEdge.closesToward(): ImageVector = when (this) {
    DockEdge.LEFT -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
    DockEdge.RIGHT -> Icons.AutoMirrored.Filled.KeyboardArrowRight
    DockEdge.TOP -> Icons.Default.KeyboardArrowUp
    DockEdge.BOTTOM -> Icons.Default.KeyboardArrowDown
}

@Composable
internal fun SkinGroundHost(content: @Composable () -> Unit) {
    when (LocalSkinTokens.current.skin) {
        Skin.STILLWATER -> StillwaterGround(Modifier.fillMaxSize(), content)
        Skin.FROST -> FrostGround(Modifier.fillMaxSize(), content)
        Skin.NYX -> NyxGround(Modifier.fillMaxSize(), content)
        else -> content()
    }
}

@Composable
private fun HandoffNoticeBar(container: AppContainer) {
    val handoff = container.listeningHandoff
    val notice by handoff.notice.collectAsState()
    var shown by remember { mutableStateOf<HandoffNotice?>(null) }
    notice?.let { shown = it }
    LaunchedEffect(notice?.id) {
        val id = notice?.id ?: return@LaunchedEffect
        delay(HandoffNoticeVisibleMs)
        handoff.dismissNotice(id)
    }
    TopNoticeSlot(visible = notice != null) {
        shown?.let { current ->
            HandoffNoticePill(current.deviceName) { handoff.dismissNotice(current.id) }
        }
    }
}

@Composable
private fun TrackActionNoticeBar(actions: TrackActionsPresenter, modifier: Modifier = Modifier) {
    val notice by actions.notice.collectAsState()
    var shown by remember { mutableStateOf(notice) }
    notice?.let { shown = it }
    LaunchedEffect(notice?.id) {
        val id = notice?.id ?: return@LaunchedEffect
        delay(TrackActionNoticeVisibleMs)
        actions.dismissNotice(id)
    }
    AnimatedVisibility(
        visible = notice != null,
        modifier = modifier.padding(16.dp),
        enter = fadeIn(tween(HandoffNoticeEnterMs, easing = StandardEasing)) +
            slideInVertically(tween(HandoffNoticeEnterMs, easing = StandardEasing)) { it / 2 },
        exit = fadeOut(tween(HandoffNoticeExitMs, easing = StandardEasing)),
    ) {
        shown?.let { current -> TrackActionNoticePill(current.message) }
    }
}

/** Confirms a track menu action; quieter than a failure and gone on its own. */
@Composable
internal fun TrackActionNoticePill(message: String) {
    Surface(
        shape = LocalSkinTokens.current.rounding.full,
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, LocalKainosPalette.current.hair),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
        modifier = Modifier
            .widthIn(max = 480.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            message,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

@Composable
internal fun FailureBar(failures: StateFlow<Set<AppFailure>>) {
    val failure = failures.collectAsState().value.shown
    var last by remember { mutableStateOf<AppFailure?>(null) }
    failure?.let { last = it }
    LaunchedEffect(failure) { AppFailures.holdOnScreen(failure) }
    TopNoticeSlot(visible = failure != null) {
        last?.let { FailureNotice(it.message, onDismiss = AppFailures::dismiss) }
    }
}

@Composable
internal fun FailureNotice(message: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(LocalSkinTokens.current.rounding.large),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, LocalKainosPalette.current.hair),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shadowElevation = 2.dp,
        modifier = Modifier
            .widthIn(max = 480.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp).weight(1f, fill = false),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss")
            }
        }
    }
}

@Composable
private fun TopNoticeSlot(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.fillMaxWidth(),
        enter = expandVertically(tween(HandoffNoticeEnterMs, easing = StandardEasing), expandFrom = Alignment.Top) +
            fadeIn(tween(HandoffNoticeEnterMs, easing = StandardEasing)),
        exit = shrinkVertically(tween(HandoffNoticeExitMs, easing = StandardEasing), shrinkTowards = Alignment.Top) +
            fadeOut(tween(HandoffNoticeExitMs, easing = StandardEasing)),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                // Now Playing draws under the status bar, so the pill must inset itself there.
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

@Composable
internal fun HandoffNoticePill(deviceName: String, onDismiss: () -> Unit) {
    Surface(
        shape = LocalSkinTokens.current.rounding.full,
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, LocalKainosPalette.current.hair),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
        modifier = Modifier
            .widthIn(max = 480.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Devices,
                contentDescription = null,
                tint = LocalKainosPalette.current.accent(AccentSlot.Blue, AccentUse.Mark, MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.size(20.dp),
            )
            Text(
                "Continued from $deviceName",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp).weight(1f, fill = false),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss")
            }
        }
    }
}

private const val HandoffNoticeVisibleMs = 6_000L
private const val TrackActionNoticeVisibleMs = 2_500L
private const val HandoffNoticeEnterMs = 300
private const val HandoffNoticeExitMs = 200
private val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

@Composable
internal fun DesktopMiniPlayer(
    player: PlayerSession,
    track: Track,
    canSkipNext: () -> Boolean,
    onOpen: () -> Unit,
    sheet: PlayerSheetState? = null,
) {
    val playback = player.nowPlaying.collectAsState()
    val now by remember(playback) { derivedStateOf { playback.value.copy(positionMs = 0) } }
    val durationMs = knownDurationMs(now.durationMs, track.durationMs)
    MiniPlayerBar(
        title = track.title,
        artist = track.artistLine,
        artwork = track.artwork,
        isPlaying = now.isPlaying,
        providerLabel = now.resolved?.source?.provider?.displayName,
        canSkipNext = canSkipNext(),
        progress = { playbackProgress(playback.value.positionMs, durationMs) },
        buffering = now.buffering,
        durationMs = durationMs,
        onOpen = onOpen,
        onToggle = { player.togglePlayPause() },
        onNext = { player.skipToNext() },
        sheet = sheet,
        onPrevious = { player.skipToPrevious() },
        onCoverBounds = { sheet?.mini = it },
    )
}

/** What the hand holds while the player is carried: the cover and the song, or the pane's name when nothing plays. */
@Composable
private fun DockCarryBody(track: Track?) {
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (track != null) {
            ArtworkImage(track.artwork, contentDescription = track.title, modifier = Modifier.size(44.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                track?.title ?: "Now playing",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                track?.artistLine ?: "Nothing playing",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The app chrome only depends on track identity/metadata, never transport position. */
@Composable
internal fun playbackChromeTrack(nowPlaying: StateFlow<NowPlayingState>): State<Track?> =
    remember(nowPlaying) { nowPlaying.map { it.track }.distinctUntilChanged() }
        .collectAsState(initial = nowPlaying.value.track)

/** Where the app-long track menu sends Go to and Start radio; the scaffold points these at itself. */
private class MenuRoutes {
    var open: (CollectionRef) -> Unit = {}
    var radio: (List<Track>, String?) -> Boolean = { _, _ -> false }
}
