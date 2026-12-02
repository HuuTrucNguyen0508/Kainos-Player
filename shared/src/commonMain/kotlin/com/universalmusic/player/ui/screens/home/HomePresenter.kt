package com.universalmusic.player.ui.screens

import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.history.PlayHistory
import com.universalmusic.player.data.library.HomePinKind
import com.universalmusic.player.data.local.AddedTrack
import com.universalmusic.player.data.library.PersistedHomePin
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.domain.echo.EchoStatus
import com.universalmusic.player.domain.matching.DuplicateGroups
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.defaultLocalMusicFolder
import com.universalmusic.player.platform.localEpochDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class HomeUiState(
    val recent: List<Track>,
    val homePins: List<PersistedHomePin>,
    val sessionFocus: SessionFocus?,
    val resolvedPins: List<ResolvedHomePin>,
    val pinSuggestions: List<PinSuggestion>,
    val loadedDiscover: Playlist?,
    val empty: Boolean,
    /** False until saved data has loaded, so a returning listener never sees the first-run screen. */
    val ready: Boolean,
    val sources: List<SourceReadiness>,
    /** Music is here but nothing has played yet; the local source says whether it can. */
    val firstSound: SourceReadiness?,
    val favorites: FavoritesSummary,
    val shelves: List<HomeShelf>,
    val mixes: List<SmartMix>,
    /** Ids of today's mixes already saved as playlists. */
    val savedMixIds: Set<String>,
    val libraryLines: List<LibraryLine>,
    val localTrackCount: Int,
    val discoverBusy: Boolean,
    val discoverError: String?,
    val pinError: String?,
    val actionMessage: String?,
    /** The last Smart mix saved as a playlist, shown under the mixes. */
    val mixNote: String?,
)

/** [mixes] is null until the first build ends. */
private data class MixSlice(val mixes: List<SmartMix>?, val saved: Map<String, Long>)

private data class HomeActionUi(
    val discoverBusy: Boolean = false,
    val discoverError: String? = null,
    val pinBusyId: String? = null,
    val pinError: String? = null,
    val actionMessage: String? = null,
    val mixNote: String? = null,
)

internal class HomePresenter(
    private val recentlyPlayed: StateFlow<List<Track>>,
    private val homePins: StateFlow<List<PersistedHomePin>>,
    private val favoriteIds: StateFlow<Set<String>>,
    private val savedTracks: StateFlow<List<Track>>,
    private val spotifyTracks: StateFlow<List<Track>>,
    private val spotifyState: StateFlow<ProviderState>,
    private val youtubeState: StateFlow<ProviderState>,
    private val localState: StateFlow<ProviderState>,
    private val localTracks: StateFlow<List<Track>>,
    private val discoverWeekly: StateFlow<Playlist?>,
    private val kainosPlaylists: StateFlow<List<PersistedKainosPlaylist>>,
    private val spotifyPlaylists: StateFlow<List<Playlist>>,
    private val nowPlaying: StateFlow<NowPlayingState>,
    private val settings: StateFlow<AppSettings>,
    private val ready: StateFlow<Boolean>,
    private val sources: StateFlow<List<SourceReadiness>>,
    private val pickFolder: () -> Unit,
    private val defaultMusicFolder: () -> String,
    private val tracksInLocalFolder: (String) -> List<Track>,
    private val loadSpotifyPlaylistTracks: suspend (String) -> List<Track>,
    private val playKainosPlaylist: (String) -> Boolean,
    private val playAlbumById: (String) -> Boolean,
    private val playLocalFolder: (String) -> Boolean,
    private val playFavoritesTracks: (shuffle: Boolean) -> Boolean,
    private val resumeListeningSession: () -> Unit,
    private val moveHomePin: (String, Int) -> Unit,
    private val unpinHome: (String) -> Unit,
    private val pinSuggestionHome: (PinSuggestion) -> Unit,
    private val scope: CoroutineScope,
    private val retryLocal: () -> Unit = {},
    private val playHistory: StateFlow<PlayHistory> = MutableStateFlow(PlayHistory.EMPTY),
    private val recentlyAdded: StateFlow<List<AddedTrack>> = MutableStateFlow(emptyList()),
    private val clock: () -> Long = ::currentTimeMillis,
    private val duplicates: StateFlow<DuplicateGroups> = MutableStateFlow(DuplicateGroups.NONE),
    private val smartMixes: StateFlow<List<SmartMix>?> = MutableStateFlow(emptyList()),
    private val createPlaylist: (String, List<Track>) -> Unit = { _, _ -> },
    /** Mix id to the local day it was saved; held outside the presenter so it outlasts Home. */
    private val savedMixes: MutableStateFlow<Map<String, Long>> = MutableStateFlow(emptyMap()),
    /** Kept out of [state]: the gateway's replies must not rebuild the landing page. */
    val echo: StateFlow<EchoStatus?> = MutableStateFlow(null),
) {
    // Home reads track and play state only. Position ticks must not rebuild the landing page.
    private val stableNow = nowPlaying
        .map { it.copy(positionMs = 0) }
        .distinctUntilChanged()

    private val actions = MutableStateFlow(HomeActionUi())

    val state: StateFlow<HomeUiState> = combine(
        combine(
            recentlyPlayed,
            homePins,
            favoriteIds,
            kainosPlaylists,
            spotifyPlaylists,
        ) { recent, pins, favorites, kainos, spotifyLists ->
            LibrarySlice(recent, pins, favorites, kainos, spotifyLists)
        },
        combine(
            spotifyState,
            youtubeState,
            localState,
            localTracks,
            discoverWeekly,
        ) { spotify, youtube, local, tracks, discover ->
            ProviderSlice(spotify, youtube, local, tracks, discover)
        },
        combine(savedTracks, spotifyTracks, playHistory, recentlyAdded, duplicates) { saved, spotify, history, added, hidden ->
            CatalogSlice(saved, spotify, history, added, hidden)
        },
        combine(stableNow, settings, actions, ready, sources) { now, appSettings, action, loaded, readiness ->
            PlaybackSlice(now, appSettings, action, loaded, readiness)
        },
        combine(smartMixes, savedMixes, ::MixSlice),
    ) { library, providers, catalog, playback, mixes ->
        derive(library, providers, catalog, playback, mixes)
    }.stateIn(scope, SharingStarted.Eagerly, snapshot())

    fun retryLocalLibrary() = retryLocal()

    fun pickMusicFolder() = pickFolder()

    fun playLocalLibrary(onPlayTracks: (List<Track>, Int) -> Unit) {
        onPlayTracks(localTracks.value, 0)
    }

    fun clearActionMessage() {
        actions.update { it.copy(actionMessage = null) }
    }

    /** A mix plays as an ordinary queue: no radio follows it when it ends. */
    fun playMix(mix: SmartMix, onPlayTracks: (List<Track>, Int) -> Unit) {
        actions.update { it.copy(mixNote = null) }
        onPlayTracks(mix.tracks, 0)
    }

    fun saveMix(mix: SmartMix) {
        val title = mixTitle(mix.identity)
        createPlaylist(title, mix.tracks)
        savedMixes.update { it + (mix.id to localEpochDay(clock())) }
        actions.update { it.copy(mixNote = "Saved \"$title\" to your playlists.") }
    }

    fun movePin(id: String, delta: Int) {
        moveHomePin(id, delta)
    }

    fun unpin(id: String) {
        unpinHome(id)
    }

    fun pinSuggestion(suggestion: PinSuggestion) {
        pinSuggestionHome(suggestion)
    }

    fun resumeListening(onOpenNowPlaying: () -> Unit) {
        actions.update { it.copy(actionMessage = null) }
        resumeListeningSession()
        onOpenNowPlaying()
    }

    fun playFavorites(shuffle: Boolean = false, onOpenNowPlaying: () -> Unit) {
        actions.update { it.copy(actionMessage = null) }
        if (playFavoritesTracks(shuffle)) {
            onOpenNowPlaying()
        } else {
            val message = if (favoriteIds.value.isEmpty()) {
                "Heart a song from Now Playing or its menu to build favorites."
            } else {
                "Favorites need a connection or local file to play."
            }
            actions.update { it.copy(actionMessage = message) }
        }
    }

    fun playDiscover(
        playlist: Playlist,
        onPlayTracks: (List<Track>, Int) -> Unit,
        onOpenNowPlaying: () -> Unit,
    ) {
        scope.launch {
            actions.update { it.copy(discoverBusy = true, discoverError = null) }
            try {
                val tracks = playlist.tracks.takeIf { it.isNotEmpty() }
                    ?: loadSpotifyPlaylistTracks(playlist.source.providerEntityId)
                if (tracks.isEmpty()) {
                    actions.update {
                        it.copy(
                            discoverError =
                                "Discover Weekly has no playable tracks. Paste your share link in Settings → Music sources, then refresh.",
                        )
                    }
                } else {
                    onPlayTracks(tracks, 0)
                    onOpenNowPlaying()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                actions.update {
                    it.copy(discoverError = failure.message ?: "Could not load Discover Weekly.")
                }
            } finally {
                actions.update { it.copy(discoverBusy = false) }
            }
        }
    }

    fun playPin(
        resolved: ResolvedHomePin,
        onPlayTracks: (List<Track>, Int) -> Unit,
        onOpenNowPlaying: () -> Unit,
    ) {
        val pin = resolved.pin
        when (resolved.status) {
            PinStatus.DISCONNECTED -> {
                actions.update { it.copy(pinError = "Connect Spotify in Settings to play \"${pin.title}\".") }
                return
            }
            PinStatus.RATE_LIMITED -> {
                actions.update { it.copy(pinError = "Spotify is rate-limited. Try again in a moment.") }
                return
            }
            PinStatus.MISSING -> {
                actions.update { it.copy(pinError = resolved.detail) }
                return
            }
            PinStatus.EMPTY -> {
                actions.update { it.copy(pinError = "\"${pin.title}\" has nothing to play yet.") }
                return
            }
            PinStatus.LOADING, PinStatus.ERROR -> return
            PinStatus.READY -> Unit
        }
        scope.launch {
            actions.update { it.copy(pinBusyId = pin.id, pinError = null) }
            try {
                val played = when (pin.kind) {
                    HomePinKind.KAINOS_PLAYLIST -> playKainosPlaylist(pin.targetId)
                    HomePinKind.ALBUM -> playAlbumById(pin.targetId)
                    HomePinKind.LOCAL_FOLDER -> playLocalFolder(pin.targetId)
                    HomePinKind.PROVIDER_PLAYLIST -> {
                        val entityId = pin.providerEntityId
                            ?: pin.targetId.removePrefix("spotify-playlist:")
                        val tracks = loadSpotifyPlaylistTracks(entityId)
                        if (tracks.isEmpty()) {
                            actions.update { it.copy(pinError = "No playable tracks in \"${pin.title}\".") }
                            false
                        } else {
                            onPlayTracks(tracks, 0)
                            true
                        }
                    }
                }
                if (played) {
                    onOpenNowPlaying()
                } else if (actions.value.pinError == null) {
                    actions.update { it.copy(pinError = "Could not play \"${pin.title}\".") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                actions.update { it.copy(pinError = failure.message ?: "Could not play \"${pin.title}\".") }
            } finally {
                actions.update { it.copy(pinBusyId = null) }
            }
        }
    }

    private fun snapshot(): HomeUiState = derive(
        LibrarySlice(
            recentlyPlayed.value,
            homePins.value,
            favoriteIds.value,
            kainosPlaylists.value,
            spotifyPlaylists.value,
        ),
        ProviderSlice(
            spotifyState.value,
            youtubeState.value,
            localState.value,
            localTracks.value,
            discoverWeekly.value,
        ),
        CatalogSlice(savedTracks.value, spotifyTracks.value, playHistory.value, recentlyAdded.value, duplicates.value),
        PlaybackSlice(
            nowPlaying.value.copy(positionMs = 0),
            settings.value,
            actions.value,
            ready.value,
            sources.value,
        ),
        MixSlice(smartMixes.value, savedMixes.value),
    )

    private fun derive(
        library: LibrarySlice,
        providers: ProviderSlice,
        catalog: CatalogSlice,
        playback: PlaybackSlice,
        mixSlice: MixSlice,
    ): HomeUiState {
        val mixes = mixSlice.mixes.orEmpty()
        // Liked Songs alone can make mixes, so until the first build such a listener may not be new.
        val mixesPending = mixSlice.mixes == null && catalog.spotify.isNotEmpty()
        val now = playback.now
        val action = playback.action
        val folders = configuredMusicFolders(
            playback.settings.localMusicFolders,
            playback.settings.localMusicFoldersConfigured,
            defaultMusicFolder(),
        )
        // Folder pins can name a subfolder picked in Library → Folders, not only a configured root.
        val pinnedFolders = library.homePins.filter { it.kind == HomePinKind.LOCAL_FOLDER }.map { it.targetId }
        val counts = folderTrackCounts((folders + pinnedFolders).distinct(), tracksInLocalFolder)
        val recent = homeRecentWithoutDuplicates(
            library.recent,
            providers.localTracks + catalog.saved + catalog.spotify,
            catalog.duplicates,
        )
        val focus = sessionFocusOf(now.track, now.isPlaying, recent)
        val discover = loadedDiscoverPlaylist(providers.discover)
        val favorites = favoritesSummary(
            library.favorites,
            catalog.saved + providers.localTracks + catalog.spotify,
        )
        return HomeUiState(
            recent = recent,
            homePins = library.homePins,
            sessionFocus = focus,
            resolvedPins = resolveHomePins(
                homePins = library.homePins,
                kainosPlaylists = library.kainos,
                spotifyPlaylists = library.spotifyPlaylists,
                localTracks = providers.localTracks,
                folders = folders,
                folderTrackCounts = counts,
                spotifyState = providers.spotifyState,
                busyPinId = action.pinBusyId,
            ),
            pinSuggestions = pinSuggestions(
                homePins = library.homePins,
                kainosPlaylists = library.kainos,
                spotifyPlaylists = library.spotifyPlaylists,
                spotifyState = providers.spotifyState,
                localTracks = providers.localTracks,
                folders = folders,
                folderTrackCounts = counts,
            ),
            loadedDiscover = discover,
            // Liked Songs alone can make mixes, and a listener with mixes is not new here.
            empty = mixes.isEmpty() && homeIsEmpty(
                recent,
                providers.localTracks,
                discover,
                library.homePins,
                library.favorites,
                now.track,
            ),
            ready = playback.ready && !mixesPending,
            sources = playback.sources,
            firstSound = playback.sources.firstOrNull { it.source == MusicSource.Local }
                ?.takeIf { playback.ready && providers.localTracks.isNotEmpty() && recent.isEmpty() && now.track == null },
            favorites = favorites,
            shelves = homeShelves(
                history = catalog.history,
                favorites = library.favorites,
                catalog = providers.localTracks + catalog.saved + catalog.spotify,
                recentlyAdded = catalog.added,
                nowMs = clock(),
                duplicates = catalog.duplicates,
            ),
            mixes = mixes,
            // A mix keeps its id from day to day while its songs change, so a save counts for its day.
            savedMixIds = localEpochDay(clock()).let { today -> mixSlice.saved.filterValues { it == today }.keys },
            libraryLines = libraryLines(playback.sources, favorites, library.kainos.size),
            localTrackCount = providers.localTracks.size,
            discoverBusy = action.discoverBusy,
            discoverError = action.discoverError,
            pinError = action.pinError,
            actionMessage = action.actionMessage,
            mixNote = action.mixNote,
        )
    }

    private data class LibrarySlice(
        val recent: List<Track>,
        val homePins: List<PersistedHomePin>,
        val favorites: Set<String>,
        val kainos: List<PersistedKainosPlaylist>,
        val spotifyPlaylists: List<Playlist>,
    )

    private data class ProviderSlice(
        val spotifyState: ProviderState,
        val youtubeState: ProviderState,
        val localState: ProviderState,
        val localTracks: List<Track>,
        val discover: Playlist?,
    )

    private data class CatalogSlice(
        val saved: List<Track>,
        val spotify: List<Track>,
        val history: PlayHistory,
        val added: List<AddedTrack>,
        val duplicates: DuplicateGroups = DuplicateGroups.NONE,
    )

    private data class PlaybackSlice(
        val now: NowPlayingState,
        val settings: AppSettings,
        val action: HomeActionUi,
        val ready: Boolean,
        val sources: List<SourceReadiness>,
    )

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope): HomePresenter = HomePresenter(
            recentlyPlayed = container.library.recentlyPlayed,
            homePins = container.library.homePins,
            favoriteIds = container.library.favoriteIds,
            savedTracks = container.library.savedTracks,
            spotifyTracks = container.spotifyTracks,
            spotifyState = container.spotify.state,
            youtubeState = container.youtube.state,
            localState = container.local.state,
            localTracks = container.local.libraryTracks,
            discoverWeekly = container.spotifyDiscoverWeekly,
            kainosPlaylists = container.kainosPlaylists.playlists,
            spotifyPlaylists = container.spotifyPlaylists,
            nowPlaying = container.player.nowPlaying,
            settings = container.settings,
            ready = container.ready,
            sources = SourcesPresenter.from(container, scope).state,
            pickFolder = container::addLocalMusicFolderFromPicker,
            retryLocal = container::refreshLocalLibrary,
            defaultMusicFolder = ::defaultLocalMusicFolder,
            tracksInLocalFolder = container::tracksInLocalFolder,
            loadSpotifyPlaylistTracks = container::loadSpotifyPlaylistTracks,
            playKainosPlaylist = container::playKainosPlaylist,
            playAlbumById = container::playAlbumById,
            playLocalFolder = container::playLocalFolder,
            playFavoritesTracks = { shuffle -> container.playFavorites(shuffle) },
            resumeListeningSession = container::resumeListening,
            moveHomePin = { id, delta -> container.library.moveHomePin(id, delta) },
            unpinHome = { id -> container.library.unpinHome(id) },
            pinSuggestionHome = { suggestion ->
                container.library.pinHome(
                    kind = suggestion.kind,
                    targetId = suggestion.targetId,
                    title = suggestion.title,
                    subtitle = suggestion.subtitle,
                    artworkUrl = suggestion.artwork?.url,
                    providerEntityId = suggestion.providerEntityId,
                )
            },
            scope = scope,
            playHistory = container.listeningHistory.history,
            recentlyAdded = container.local.recentlyAdded,
            duplicates = container.duplicateGroups,
            smartMixes = container.smartMixes,
            createPlaylist = { title, tracks -> container.kainosPlaylists.create(title, tracks) },
            savedMixes = container.savedSmartMixes,
            echo = container.echoStatus?.status ?: MutableStateFlow(null),
        )
    }
}
