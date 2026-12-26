package com.universalmusic.player.ui.screens

import com.universalmusic.player.ui.OnTabReselected
import com.universalmusic.player.ui.rememberTabScrollState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.ui.components.DisplayHero
import com.universalmusic.player.ui.components.Slip
import com.universalmusic.player.ui.components.isNyx
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.NyxLightTokens

@Composable
internal fun HomeScreen(
    container: AppContainer,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onOpenSettings: (SettingsTarget) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    trackActions: TrackActionsPresenter,
    playerPaneVisible: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val presenter = remember(container) { HomePresenter.from(container, scope) }
    val bindings = LocalRadioBindings.current
    LaunchedEffect(container) { container.recheckSourceTools() }
    HomeContent(presenter, onPlayTracks, onOpenNowPlaying, onOpenSettings, onOpenSearch, onOpenLibrary, playerPaneVisible, trackActions, bindings?.rewind)
}

@Composable
internal fun HomeContent(
    presenter: HomePresenter,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onOpenSettings: (SettingsTarget) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    playerPaneVisible: Boolean = false,
    trackActions: TrackActionsPresenter? = null,
    rewind: RewindPresenter? = null,
) {
    val ui = presenter.state.collectAsState().value
    val history = rewind?.entries?.collectAsState()?.value.orEmpty()
    val empty = ui.empty && history.isEmpty()
    var editingPins by remember { mutableStateOf(false) }
    val sessionFocus = ui.sessionFocus
    val showSessionCard = homeSessionCardVisible(playerPaneVisible, sessionFocus)
    val openDoor: (LibraryLine) -> Unit = { line ->
        when (line.door) {
            LibraryDoor.LIBRARY -> onOpenLibrary()
            LibraryDoor.FAVORITES -> presenter.playFavorites(onOpenNowPlaying = onOpenNowPlaying)
            LibraryDoor.SETTINGS -> line.settingsTarget?.let(onOpenSettings)
            LibraryDoor.SEARCH -> onOpenSearch()
            LibraryDoor.RETRY_LOCAL -> presenter.retryLocalLibrary()
            LibraryDoor.PICK_FOLDER -> presenter.pickMusicFolder()
        }
    }
    val act: (SourceAction) -> Unit = { action ->
        when (action) {
            SourceAction.RetryLocal -> presenter.retryLocalLibrary()
            SourceAction.PickMusicFolder -> presenter.pickMusicFolder()
            SourceAction.OpenLibrary -> onOpenLibrary()
            SourceAction.OpenSearch -> onOpenSearch()
            is SourceAction.OpenSettings -> onOpenSettings(action.target)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val firstRunTop = (maxHeight * .1f).coerceIn(28.dp, 96.dp)
        val hasHistory = history.isNotEmpty() || ui.shelves.isNotEmpty() || ui.mixes.isNotEmpty() ||
            continueListeningTracks(ui.recent, ui.sessionFocus, playerPaneVisible).isNotEmpty()
        val layout = homeColumns(maxWidth, hasHistory)
        // Each grid is sized against the column it sits in, not the page.
        val columns = continueListeningColumns((layout.end ?: layout.start).value.toInt())
        val continueListening = remember(ui.recent, ui.sessionFocus, playerPaneVisible, columns) {
            continueListeningTracks(ui.recent, ui.sessionFocus, playerPaneVisible, limit = continueListeningLimit(columns))
        }
        // The hero shares its row with the library card (and Discover when present).
        val heroShare = if (layout.cardsInRow) 1.25f / (if (ui.loadedDiscover != null) 3.25f else 2.25f) else 1f
        val heroStacked = layout.start * heroShare < 440.dp
        val compactActions = maxWidth < 600.dp

        val tide = com.universalmusic.player.ui.theme.isTidelight()
        val openRewind: (() -> Unit)? = if (trackActions != null && history.isNotEmpty()) {
            { trackActions.goTo(CollectionRef.Rewind(history)) }
        } else null
        val session: @Composable () -> Unit = {
            if (showSessionCard && sessionFocus != null) {
                if (!tide) Spacer(Modifier.height(16.dp))
                SessionCard(
                    focus = sessionFocus,
                    onRewind = openRewind,
                    onOpenNowPlaying = onOpenNowPlaying,
                    onResume = { presenter.resumeListening(onOpenNowPlaying) },
                    onPlayLast = { track, queue ->
                        presenter.clearActionMessage()
                        onPlayTracks(queue, lastPlayedStartIndex(queue, track))
                        onOpenNowPlaying()
                    },
                )
            }
            else if (tide) TideHomeHeader(null, onOpenLibrary, onOpenLibrary, openRewind)
        }

        val discover: @Composable (Modifier) -> Unit = { m ->
            ui.loadedDiscover?.let { playlist ->
                Slip(m) {
                    DiscoverBlock(
                        playlist = playlist,
                        busy = ui.discoverBusy,
                        onClick = { presenter.playDiscover(playlist, onPlayTracks, onOpenNowPlaying) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
        // "Start something": the cards that begin listening, and the pins.
        val cards: @Composable ColumnScope.() -> Unit = {
            // The Echo plays apart from this app, so its card shows even beside the Now Playing pane.
            EchoOnHome(presenter.echo)

            if (!tide) session()

            ui.firstSound?.let { local ->
                Spacer(Modifier.height(16.dp))
                FirstSoundCard(local, onPlay = { presenter.playLocalLibrary(onPlayTracks) }, onAct = act)
            }

            if (!tide) Spacer(Modifier.height(16.dp))
            val favorites: @Composable (Modifier) -> Unit = { m ->
                FavoritesHero(
                    favorites = ui.favorites,
                    stacked = heroStacked,
                    compactActions = compactActions,
                    onPlay = { presenter.playFavorites(onOpenNowPlaying = onOpenNowPlaying) },
                    onShuffle = { presenter.playFavorites(shuffle = true, onOpenNowPlaying = onOpenNowPlaying) },
                    modifier = m,
                )
            }
            val library: @Composable (Modifier) -> Unit = { m -> LibraryCard(ui.libraryLines, openDoor, m) }
            if (tide) {
                favorites(Modifier.fillMaxWidth())
            } else if (layout.cardsInRow) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (ui.loadedDiscover != null) discover(Modifier.weight(1f).fillMaxHeight())
                    favorites(Modifier.weight(1.25f).fillMaxHeight())
                    library(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    discover(Modifier.fillMaxWidth())
                    favorites(Modifier.fillMaxWidth())
                    library(Modifier.fillMaxWidth())
                }
            }
            listOfNotNull(ui.actionMessage, ui.discoverError).forEach { message ->
                Text(
                    message,
                    color = if (message == ui.discoverError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        val pins: @Composable ColumnScope.() -> Unit = {
            if (!tide) Spacer(Modifier.height(20.dp))
            PinnedSection(
                resolvedPins = ui.resolvedPins,
                editingPins = editingPins,
                onToggleEditing = { editingPins = !editingPins },
                onPlayPin = { presenter.playPin(it, onPlayTracks, onOpenNowPlaying) },
                onMoveUp = { presenter.movePin(it, -1) },
                onMoveDown = { presenter.movePin(it, 1) },
                onRemove = { id ->
                    presenter.unpin(id)
                    if (ui.homePins.size <= 1) editingPins = false
                },
            )
            if (ui.resolvedPins.isNotEmpty() && ui.pinSuggestions.isNotEmpty()) Spacer(Modifier.height(12.dp))
            PinSuggestionsSection(
                suggestions = ui.pinSuggestions,
                onPlay = { presenter.playPin(it.asResolvedPin(), onPlayTracks, onOpenNowPlaying) },
                onPin = presenter::pinSuggestion,
            )
            ui.pinError?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
        // "Pick up where you left off": what you played, today's mixes, and the history shelves.
        val recent: @Composable ColumnScope.() -> Unit = {
            if (trackActions != null) {
                RewindEntryPoint(history) { trackActions.goTo(CollectionRef.Rewind(history)) }
            }
            ContinueListeningSection(
                tracks = continueListening,
                columns = columns,
                onPlayTracks = onPlayTracks,
                trackActions = trackActions,
            )
        }
        val mixes: @Composable ColumnScope.() -> Unit = {
            if (ui.mixes.isNotEmpty() && continueListening.isNotEmpty()) Spacer(Modifier.height(20.dp))
            SmartMixShelf(
                mixes = ui.mixes,
                columns = columns,
                savedIds = ui.savedMixIds,
                note = ui.mixNote,
                onPlay = { presenter.playMix(it, onPlayTracks) },
                onSave = presenter::saveMix,
            )
        }
        val shelf: @Composable ColumnScope.(Int) -> Unit = { index ->
            if (index > 0 || continueListening.isNotEmpty() || ui.mixes.isNotEmpty()) Spacer(Modifier.height(20.dp))
            HistoryShelf(ui.shelves[index], columns, onPlayTracks, trackActions = trackActions)
        }
        val nyx = isNyx()
        val hero: @Composable () -> Unit = {
            DisplayHero(
                title = "Home",
                eyebrow = homeEyebrow(ui.favorites.count, ui.localTrackCount),
                ghost = ui.favorites.count.takeIf { it > 0 }?.toString(),
                accent = Accents.home,
                modifier = if (nyx) Modifier else Modifier.padding(top = 20.dp),
            )
        }
        // Keep the same list and scroll anchor when the cards switch between a stack and a row.
        val singleColumn: @Composable BoxScope.() -> Unit = {
            val list = rememberLazyListState()
            OnTabReselected { list.requestScrollToItem(0) }
            LazyColumn(
                state = list,
                modifier = Modifier.widthIn(max = layout.maxWidth).fillMaxSize().align(Alignment.TopCenter),
                contentPadding = PaddingValues(start = layout.sidePad, end = layout.sidePad, bottom = 24.dp),
            ) {
                if (!nyx) item("hero") { hero() }
                item("cards") { Column(content = cards) }
                item("pins") { Column(content = pins) }
                item("recent") {
                    Column {
                        Spacer(Modifier.height(20.dp))
                        recent()
                    }
                }
                item("mixes") { Column(content = mixes) }
                items(ui.shelves.size, key = { ui.shelves[it].kind }) { index ->
                    Column { shelf(index) }
                }
            }
        }

        val body: @Composable BoxScope.() -> Unit = body@{
            if (!empty && layout.end == null) {
                singleColumn()
                return@body
            }
            Column(
                Modifier
                    .widthIn(max = layout.maxWidth)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .verticalScroll(rememberTabScrollState())
                    .padding(start = layout.sidePad, end = layout.sidePad, bottom = 24.dp),
            ) {
                // Until saved data loads, an empty Home could still be a returning listener's.
                if (empty) {
                    if (ui.ready) FirstRun(ui.sources, act, Modifier.padding(top = firstRunTop))
                    return@Column
                }

                if (!nyx) hero()

                Row(horizontalArrangement = Arrangement.spacedBy(HomeSpreadGutter)) {
                    Column(Modifier.weight(HomeStartWeight)) {
                        cards()
                        pins()
                    }
                    // Align the first heading with the top of the first card on the left.
                    Column(Modifier.weight(1f).padding(top = 16.dp)) {
                        recent()
                        mixes()
                        ui.shelves.indices.forEach { shelf(it) }
                    }
                }
            }
        }

        if (tide) {
            val list = rememberLazyListState()
            OnTabReselected { list.requestScrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                item("session") { session() }
                val pad = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                if (empty) {
                    if (ui.ready) item("setup") { FirstRun(ui.sources, act, pad) }
                } else {
                    item("cards") { Column(pad, content = cards) }
                    item("recent") { Column(pad) { TideRecents(continueListening, trackActions, onPlayTracks) } }
                    item("pins") { Column(pad, content = pins) }
                    item("mixes") { Column(pad, content = mixes) }
                    if (ui.loadedDiscover != null) item("discover") { discover(pad.padding(top = 16.dp)) }
                    item("library") { LibraryCard(ui.libraryLines, openDoor, pad.padding(top = 16.dp)) }
                    items(ui.shelves.size, key = { ui.shelves[it].kind }) { index ->
                        Column(pad) { shelf(index) }
                    }
                }
            }
        } else if (nyx) {
            Column(Modifier.fillMaxSize()) {
                if (!empty) {
                    Box(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier
                                .widthIn(max = layout.maxWidth)
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .padding(horizontal = layout.sidePad, vertical = 20.dp),
                        ) { hero() }
                    }
                    HorizontalDivider(color = NyxLightTokens.hair)
                }
                if (!empty || ui.ready) {
                    Box(Modifier.weight(1f).fillMaxWidth().background(NyxLightTokens.slab), content = body)
                }
            }
        } else {
            body()
        }
    }
}
