package com.universalmusic.player.ui.screens

import com.universalmusic.player.ui.LocalBackEnabled
import com.universalmusic.player.ui.OnTabReselected
import com.universalmusic.player.ui.components.KainosChip
import com.universalmusic.player.ui.theme.Accents
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.CompositionLocalProvider
import com.universalmusic.player.ui.components.LocalTrackTable
import com.universalmusic.player.ui.components.isNyx
import com.universalmusic.player.ui.components.namesAlbums
import com.universalmusic.player.ui.components.trackTableColumns
import com.universalmusic.player.ui.theme.LocalNyxSpacing
import com.universalmusic.player.ui.theme.NyxLightTokens
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.library.HomePinKind
import com.universalmusic.player.domain.model.Track
import kotlinx.coroutines.flow.StateFlow

internal enum class LibraryTab { Songs, Albums, Artists, Playlists, Folders }

/** Where each visited folder was scrolled to ("" is the list of roots), so going up lands where it left. */
private val FolderScrollSaver = listSaver<MutableMap<String, Pair<Int, Int>>, String>(
    save = { positions -> positions.flatMap { (id, at) -> listOf(id, at.first.toString(), at.second.toString()) } },
    restore = { flat -> flat.chunked(3).associateTo(mutableMapOf()) { (id, index, offset) -> id to (index.toInt() to offset.toInt()) } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(
    typeAhead: StateFlow<String>,
    consumeTypeAhead: () -> String,
    presenter: LibraryPresenter,
    onPlayTracks: (List<Track>, Int) -> Unit,
    trackActions: TrackActionsPresenter,
    onPlayOffline: (List<Track>, Int) -> Unit = onPlayTracks,
    onShuffleTracks: (List<Track>) -> Unit = { tracks -> onPlayTracks(tracks.shuffled(), 0) },
    onShuffleOffline: (List<Track>) -> Unit = { tracks -> onPlayOffline(tracks.shuffled(), 0) },
    /** Library hands the app what system back / Escape should do inside it, or null when nothing. */
    onInnerBack: ((() -> Unit)?) -> Unit = {},
    /** Opens an album, artist or Kainos playlist page over Library; back returns here, scroll kept. */
    onOpenCollection: (CollectionRef) -> Unit = {},
    /** Currently playing track id, highlighted in Nyx's song list. */
    playingTrackId: String? = null,
    shortWindow: Boolean = false,
) {
    var tabName by rememberSaveable { mutableStateOf(LibraryTab.Songs.name) }
    val tab = remember(tabName) {
        runCatching { LibraryTab.valueOf(tabName) }.getOrDefault(LibraryTab.Songs)
    }
    // The tab a split Library shows beside Songs; kept narrow too, so widening finds it again.
    var lastOtherTabName by rememberSaveable { mutableStateOf<String?>(null) }
    val lastOtherTab = remember(lastOtherTabName) {
        lastOtherTabName?.let { name -> LibraryTab.entries.firstOrNull { it.name == name } }
    }
    var split by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var queryField by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val query = queryField.text
    val searchFocusRequester = remember { FocusRequester() }
    var searchFocused by remember { mutableStateOf(false) }
    // True from the first type-ahead keystroke until the field loses focus, so a burst of
    // keys typed before focus lands appends instead of restarting the search.
    var typeAheadActive by remember { mutableStateOf(false) }
    val songsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val albumsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val artistsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val playlistsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val foldersListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val scope = rememberCoroutineScope()
    val emitted by presenter.state.collectAsState()
    val state = remember(emitted, query) { emitted.withQuery(query) }
    val otherTab = libraryOtherTab(tab, lastOtherTab, buildSet {
        if (state.albums.isNotEmpty()) add(LibraryTab.Albums)
        if (state.artists.isNotEmpty()) add(LibraryTab.Artists)
        if (state.kainosPlaylists.isNotEmpty() || state.spotifyPlaylists.isNotEmpty()) add(LibraryTab.Playlists)
        if (state.folders.isNotEmpty()) add(LibraryTab.Folders)
    })
    val shownOther = if (split) otherTab else tab
    SideEffect { presenter.setQuery(query) }
    // Rows keep the full tracks (hearts, playlists, history); only what reaches the player is cut to disk.
    val playSongs = if (state.readyOffline) onPlayOffline else onPlayTracks
    val shuffleSongs = if (state.readyOffline) onShuffleOffline else onShuffleTracks
    /** A tab the listener picked. */
    fun selectTab(item: LibraryTab) {
        tabName = item.name
        if (item != LibraryTab.Songs) lastOtherTabName = item.name
    }
    /** A press in one pane of a split Library: that pane's tab becomes the one a narrower window shows. */
    fun touchTab(item: LibraryTab) {
        tabName = item.name
        if (item != LibraryTab.Songs) lastOtherTabName = item.name
    }
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    val folderTrail = remember(state.folders, folderId) { state.folders.trailTo(folderId) }
    val folderScroll = rememberSaveable(saver = FolderScrollSaver) { mutableMapOf() }
    var pendingFolderScroll by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun openFolder(id: String?) {
        val shownId = folderTrail?.last()?.id.orEmpty()
        folderScroll[shownId] = foldersListState.firstVisibleItemIndex to foldersListState.firstVisibleItemScrollOffset
        val goingUp = id == null || folderTrail?.any { it.id == id } == true
        pendingFolderScroll = if (goingUp) folderScroll[id.orEmpty()] ?: (0 to 0) else 0 to 0
        folderId = id
    }
    LaunchedEffect(folderId) {
        val (index, offset) = pendingFolderScroll ?: return@LaunchedEffect
        pendingFolderScroll = null
        foldersListState.scrollToItem(index, offset)
    }
    val folderUp: (() -> Unit)? = folderTrail
        ?.takeIf { shownOther == LibraryTab.Folders }
        ?.let { trail -> { openFolder(trail.getOrNull(trail.lastIndex - 1)?.id) } }
    val active = LocalBackEnabled.current
    DisposableEffect(active, folderUp != null, folderTrail?.last()?.id) {
        if (!active) return@DisposableEffect onDispose {}
        onInnerBack(folderUp)
        onDispose { onInnerBack(null) }
    }
    var playlistBusyId by remember { mutableStateOf<String?>(null) }
    var playlistError by remember { mutableStateOf<String?>(null) }
    var renamePlaylistId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var deletePlaylistId by remember { mutableStateOf<String?>(null) }
    var createDraft by remember { mutableStateOf<String?>(null) }
    var dismissSpotifyError by rememberSaveable { mutableStateOf(false) }
    val refreshSpotify = {
        dismissSpotifyError = false
        presenter.refreshSpotify()
    }
    val showSpotifyError = !state.localOnly && !state.favoritesOnly && !state.readyOffline &&
        state.spotifyError != null && !dismissSpotifyError

    // Collapse on the way down; expand only after the list is back at the top so upward
    // scroll moves tracks first (enterAlways stole those gestures for the chrome).
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var chromeHeightPx by remember { mutableIntStateOf(0) }
    LibraryHeaderOffset(scrollBehavior.state, shownOther, shortWindow, chromeHeightPx)

    // Desktop type-to-search: keys typed with nothing focused land here (see Main.kt).
    LaunchedEffect(typeAhead) {
        typeAhead.collect { pending ->
            if (pending.isEmpty()) return@collect
            while (true) {
                val typed = consumeTypeAhead()
                if (typed.isEmpty()) break
                val next = (if (typeAheadActive || searchFocused) queryField.text else "") + typed
                queryField = TextFieldValue(next, selection = TextRange(next.length))
                typeAheadActive = true
                if (split) touchTab(LibraryTab.Songs) else selectTab(LibraryTab.Songs)
                scrollBehavior.state.heightOffset = 0f
                // Frame callbacks run before composition. Let the field receive its new value
                // before handing it subsequent keystrokes, including any queued during that frame.
                withFrameNanos { }
                withFrameNanos { }
            }
            searchFocusRequester.requestFocus()
        }
    }

    val selectedList = when (shownOther) {
        LibraryTab.Songs -> songsListState
        LibraryTab.Albums -> albumsListState
        LibraryTab.Artists -> artistsListState
        LibraryTab.Playlists -> playlistsListState
        LibraryTab.Folders -> foldersListState
    }
    OnTabReselected {
        selectedList.requestScrollToItem(0)
        scrollBehavior.state.heightOffset = 0f
        scrollBehavior.state.contentOffset = 0f
    }

    // Skip the first run so returning to Library keeps scroll; later filter/sort changes
    // jump to top. Do not combine LaunchedEffect(filterKeys) with snapshotFlow.drop(1):
    // restarting the effect made drop(1) discard the filter change itself.
    var skipFilterScrollReset by remember { mutableStateOf(true) }
    LaunchedEffect(state.songSort, libraryNeedle(query), state.localOnly, state.favoritesOnly, state.readyOffline) {
        if (skipFilterScrollReset) {
            skipFilterScrollReset = false
            return@LaunchedEffect
        }
        if (!shortWindow) scrollBehavior.state.heightOffset = 0f
        if (split) songsListState.scrollToItem(0)
        selectedList.scrollToItem(0)
    }

    val songsTab = @Composable { column: ColumnScope, barInList: Boolean ->
        with(column) {
            LibrarySongsTab(
                state = state,
                listState = songsListState,
                sortMenuOpen = sortMenuOpen,
                onSortMenuOpen = { sortMenuOpen = true },
                onSortMenuDismiss = { sortMenuOpen = false },
                onSortSelected = { sort ->
                    sortMenuOpen = false
                    presenter.setSort(sort)
                },
                onPlayTracks = playSongs,
                onShuffleTracks = shuffleSongs,
                trackActions = trackActions,
                onRefreshSpotify = refreshSpotify,
                trackAvailability = presenter::trackAvailability,
                barInList = barInList,
                playingTrackId = playingTrackId,
            )
        }
    }
    val songsBar = @Composable { modifier: Modifier ->
        SongsLedgerBar(
            state, sortMenuOpen, { sortMenuOpen = true }, { sortMenuOpen = false },
            { sort ->
                sortMenuOpen = false
                presenter.setSort(sort)
            },
            playSongs, shuffleSongs, refreshSpotify, modifier,
        )
    }
    val otherTabContent = @Composable { column: ColumnScope, which: LibraryTab ->
        with(column) {
            when (which) {
                LibraryTab.Songs -> Unit
                LibraryTab.Albums -> LibraryAlbumsTab(
                    state = state,
                    listState = albumsListState,
                    presenter = presenter,
                    onOpenAlbum = { album -> onOpenCollection(album.page()) },
                )
                LibraryTab.Artists -> LibraryArtistsTab(
                    state = state,
                    listState = artistsListState,
                    onOpenArtist = { entry -> onOpenCollection(CollectionRef.LibraryArtist(entry.artist.name)) },
                )
                LibraryTab.Playlists -> LibraryPlaylistsTab(
                    state = state,
                    presenter = presenter,
                    listState = playlistsListState,
                    scope = scope,
                    onPlayTracks = onPlayTracks,
                    trackActions = trackActions,
                    playlistBusyId = playlistBusyId,
                    onPlaylistBusyId = { playlistBusyId = it },
                    playlistError = playlistError,
                    onPlaylistError = { playlistError = it },
                    onOpenPlaylist = { playlist -> onOpenCollection(CollectionRef.KainosPlaylist(playlist.canonicalId, playlist.title)) },
                    renamePlaylistId = renamePlaylistId,
                    onRenamePlaylistId = { renamePlaylistId = it },
                    renameDraft = renameDraft,
                    onRenameDraft = { renameDraft = it },
                    deletePlaylistId = deletePlaylistId,
                    onDeletePlaylistId = { deletePlaylistId = it },
                    createDraft = createDraft,
                    onCreateDraft = { createDraft = it },
                )
                LibraryTab.Folders -> LibraryFoldersTab(
                    state = state,
                    listState = foldersListState,
                    trail = folderTrail,
                    onOpenFolder = ::openFolder,
                    onPlayTracks = onPlayTracks,
                    onShuffleTracks = onShuffleTracks,
                    onPinFolder = { folder, pin ->
                        if (pin) {
                            presenter.pinHome(HomePinKind.LOCAL_FOLDER, folder.id, folder.name, "Local folder")
                        } else {
                            presenter.unpinHome(HomePinKind.LOCAL_FOLDER, folder.id)
                        }
                    },
                    trackActions = trackActions,
                    trackAvailability = presenter::trackAvailability,
                )
            }
        }
    }
    val searchField = @Composable { modifier: Modifier ->
        LibrarySearchField(
            queryField = queryField,
            onQueryField = { queryField = it },
            searchFocusRequester = searchFocusRequester,
            onSearchFocusChanged = { focused ->
                searchFocused = focused
                if (!focused) typeAheadActive = false
            },
            songsShown = split || tab == LibraryTab.Songs,
            songs = state.songs,
            queueSongs = state.queueSongs,
            onPlayTracks = playSongs,
            modifier = modifier,
        )
    }
    val filters = @Composable {
        KainosChip(
            selected = state.localOnly,
            onClick = presenter::toggleLocalOnly,
            label = "Local files only",
            accent = Accents.local,
            leadingIcon = Icons.Default.SdStorage,
        )
        KainosChip(
            selected = state.favoritesOnly,
            onClick = presenter::toggleFavoritesOnly,
            label = "Favorites only",
            accent = Accents.heart,
            leadingIcon = Icons.Default.Favorite,
        )
        KainosChip(
            selected = state.readyOffline,
            onClick = presenter::toggleReadyOffline,
            label = "Ready offline",
            accent = Accents.cached,
            leadingIcon = Icons.Default.OfflinePin,
        )
    }
    val filterRow = @Composable {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { filters() }
    }
    val showAlbums = remember(state.queueSongs) { state.queueSongs.namesAlbums() }
    val nyx = isNyx()
    val nyxSpacing = LocalNyxSpacing.current
    val dividerColor = if (nyx) NyxLightTokens.hair else MaterialTheme.colorScheme.outline

    // One measurement for the whole screen: rows read the table from LocalTrackTable instead of measuring themselves.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val layout = libraryLayout(width)
        SideEffect { split = layout.split }
        val songsTable = trackTableColumns(layout.songsWidth, showAlbums, LibraryTrailingWidth, LibraryTimeEndInset)
        val otherTable = trackTableColumns(layout.otherWidth, showAlbums, LibraryTrailingWidth, LibraryTimeEndInset)
        // The list drives nested scroll. A drag on the header itself or on an empty tab
        // must also work when large text leaves no list row to grab.
        val headerDrag = if (shortWindow) Modifier.draggable(
            state = rememberDraggableState { scrollBehavior.state.heightOffset += it },
            orientation = Orientation.Vertical,
            onDragStopped = { scrollBehavior.nestedScrollConnection.onPostFling(Velocity.Zero, Velocity(0f, it)) },
        ) else Modifier
        val tide = com.universalmusic.player.ui.theme.isTidelight()
        val collapsible = shortWindow || (!layout.compactHeader && !nyx)
        Column(
            Modifier.fillMaxSize()
                .then(if (collapsible) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier)
                .then(headerDrag),
        ) {
            if (nyx && !shortWindow) {
                NyxLibrarySkyHeader(
                    compact = width < 720.dp,
                    localCount = state.localCount,
                    favoritesCount = state.favorites.size,
                    albumCount = state.albums.size,
                    folderCount = state.folders.size,
                    localState = state.localState,
                    onRefreshLocal = presenter::refreshLocal,
                )
            } else if (layout.compactHeader) {
                LibraryCompactLine(state.localState, presenter::refreshLocal, searchField, filters)
                if (showSpotifyError) LibrarySpotifyError(state.spotifyError!!) { dismissSpotifyError = true }
            } else LibraryCollapsingHeader(
                scrollBehavior = scrollBehavior,
                chromeHeightPx = chromeHeightPx,
                onChromeHeightPx = { chromeHeightPx = it },
            ) {
                if (shortWindow) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { LibraryTitleRow(state.localState, presenter::refreshLocal) }
                        searchField(Modifier.weight(1f).padding(end = 16.dp, bottom = 8.dp))
                    }
                    if (!tide) filterRow()
                } else {
                    LibraryTitleRow(state.localState, presenter::refreshLocal)
                    searchField(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
                }
                if (showSpotifyError) {
                    LibrarySpotifyError(state.spotifyError!!) { dismissSpotifyError = true }
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (nyx) Modifier.background(NyxLightTokens.slab) else Modifier),
            ) {
                if (nyx && shortWindow) {
                    LibraryTabStrip(LibraryTab.entries, tab, ::selectTab, Modifier.horizontalScroll(rememberScrollState()))
                } else if (nyx) {
                    if (showSpotifyError) {
                        LibrarySpotifyError(state.spotifyError!!) { dismissSpotifyError = true }
                    }
                    if (width >= LibraryNyxToolbarMinWidth) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = nyxSpacing.lg, vertical = nyxSpacing.sm),
                            horizontalArrangement = Arrangement.spacedBy(nyxSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!layout.split) {
                                LibraryTabStrip(LibraryTab.entries, tab, ::selectTab)
                                Spacer(Modifier.weight(1f))
                            }
                            searchField(Modifier.width(if (width >= LibraryCompactHeaderMinWidth) 340.dp else 260.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(nyxSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { filters() }
                            if (layout.split) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    } else {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = nyxSpacing.md, vertical = nyxSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(nyxSpacing.sm),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(nyxSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LibraryTabStrip(LibraryTab.entries, tab, ::selectTab)
                            }
                            searchField(Modifier.fillMaxWidth())
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(nyxSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { filters() }
                        }
                    }
                    HorizontalDivider(color = NyxLightTokens.hair)
                } else if (tide && shortWindow) {
                    // A second filter line would hide the first song after a tab reselect.
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        LibraryTabStrip(LibraryTab.entries, tab, ::selectTab)
                        filters()
                    }
                } else if (!layout.compactHeader && tide) {
                    LibraryTabStrip(LibraryTab.entries, tab, ::selectTab,
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp))
                    if (!shortWindow) filterRow()
                } else if (!layout.compactHeader) {
                    if (!shortWindow) filterRow()
                    val tabs = @Composable {
                        LibraryTab.entries.forEach { item ->
                            Tab(
                                selected = tab == item,
                                onClick = { selectTab(item) },
                                text = { Text(item.name, maxLines = 1) },
                            )
                        }
                    }
                    // Five labels do not fit a phone's width at equal shares; let them scroll there instead of wrap.
                    if (width < 520.dp) {
                        PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp, tabs = tabs)
                    } else {
                        TabRow(selectedTabIndex = tab.ordinal, tabs = tabs)
                    }
                }
                if (layout.split) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        Column(
                            Modifier
                                .weight(LibrarySongsShare)
                                .fillMaxHeight()
                                .onAnyPress { touchTab(LibraryTab.Songs) },
                        ) {
                            songsBar(Modifier.height(LibraryTabLineHeight))
                            CompositionLocalProvider(LocalTrackTable provides songsTable) {
                                songsTab(this, false)
                            }
                        }
                        ContentPaneSeam()
                        Column(
                            Modifier
                                .weight(1f - LibrarySongsShare)
                                .fillMaxHeight()
                                .onAnyPress { touchTab(otherTab) },
                        ) {
                            LibraryTabStrip(LibraryTab.entries - LibraryTab.Songs, otherTab, ::selectTab, Modifier.height(LibraryTabLineHeight))
                            HorizontalDivider(color = dividerColor)
                            CompositionLocalProvider(LocalTrackTable provides otherTable) {
                                otherTabContent(this, otherTab)
                            }
                        }
                    }
                } else {
                    if (layout.compactHeader && !nyx) {
                        Row(
                            Modifier.fillMaxWidth().height(LibraryTabLineHeight).padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LibraryTabStrip(LibraryTab.entries, tab, ::selectTab, Modifier.fillMaxHeight())
                            if (tab == LibraryTab.Songs) songsBar(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                        }
                        HorizontalDivider(color = dividerColor)
                    }
                    if (tab == LibraryTab.Songs) {
                        CompositionLocalProvider(LocalTrackTable provides songsTable) {
                            songsTab(this, !layout.compactHeader || nyx)
                        }
                    } else {
                        CompositionLocalProvider(LocalTrackTable provides otherTable) {
                            otherTabContent(this, tab)
                        }
                    }
                }
            }
        }
    }
}

/** The tab line under a wide Library's title line: tabs, count, Sort and Play all. */
private val LibraryTabLineHeight = 48.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryHeaderOffset(
    state: TopAppBarState,
    shownOther: LibraryTab,
    shortWindow: Boolean,
    chromeHeightPx: Int,
) {
    SideEffect {
        if (chromeHeightPx > 0) {
            state.heightOffsetLimit = -chromeHeightPx.toFloat()
        }
    }
    if (!shortWindow || chromeHeightPx > 0) {
        LaunchedEffect(shownOther, shortWindow) {
            state.heightOffset = if (shortWindow) state.heightOffsetLimit else 0f
        }
    }
}
