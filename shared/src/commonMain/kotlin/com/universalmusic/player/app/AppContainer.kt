package com.universalmusic.player.app

import com.universalmusic.player.data.cache.HeartedAudioCacheEntry
import com.universalmusic.player.data.equalizer.EqualizerRepository
import com.universalmusic.player.domain.radio.planSmartShuffle
import com.universalmusic.player.data.feature.FeatureRepository
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.local.LocalFeaturePass
import com.universalmusic.player.data.local.createLocalFeatureAnalyzer
import com.universalmusic.player.data.sync.FeatureSyncDocument
import com.universalmusic.player.data.sync.FeatureSyncPort
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.domain.history.listeningSittings
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.source.DeezerSource
import com.universalmusic.player.domain.radio.source.ListenBrainzSource
import com.universalmusic.player.domain.radio.source.RadioLookups
import com.universalmusic.player.domain.radio.source.SpotifyRadioSource
import com.universalmusic.player.domain.radio.source.SpotifyTrackFinder
import com.universalmusic.player.domain.radio.source.YouTubeMusicSource
import com.universalmusic.player.domain.radio.source.YouTubeTrackFinder
import com.universalmusic.player.data.local.LocalEqPass
import com.universalmusic.player.data.local.LocalLoudnessPass
import com.universalmusic.player.data.local.createLocalEqAnalyzer
import com.universalmusic.player.data.local.createLocalLoudnessAnalyzer
import com.universalmusic.player.data.loudness.LoudnessRepository
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.sync.EqSyncDocument
import com.universalmusic.player.data.sync.EqSyncPort
import com.universalmusic.player.data.sync.LoudnessSyncDocument
import com.universalmusic.player.data.sync.LoudnessSyncPort
import com.universalmusic.player.platform.createEqStore
import com.universalmusic.player.platform.createFeatureStore
import com.universalmusic.player.platform.createRadioLookupCache
import com.universalmusic.player.platform.createLoudnessStore
import com.universalmusic.player.platform.createSpotifyLibraryStore
import com.universalmusic.player.platform.createHomeSyncSkipStore
import kotlinx.coroutines.async
import com.universalmusic.player.data.backup.BackupRestoreCounts
import com.universalmusic.player.data.backup.KainosBackupFile
import com.universalmusic.player.data.backup.KainosBackupService
import com.universalmusic.player.data.cache.MetadataArtworkCache
import com.universalmusic.player.data.cache.MetadataCacheStats
import com.universalmusic.player.data.cache.CachedAudioCopies
import com.universalmusic.player.data.cache.HeartedAudioCacheService
import com.universalmusic.player.data.cache.HeartedAudioCacheStats
import com.universalmusic.player.data.cache.toLocalPlaybackSource
import com.universalmusic.player.data.cache.offlineOnly
import com.universalmusic.player.data.cache.offlineQueue
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.data.history.ListeningHistory
import com.universalmusic.player.data.history.SmartMixFeed
import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.library.UserLibraryStore
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.playlist.KainosPlaylistStore
import com.universalmusic.player.data.session.ListeningCommit
import com.universalmusic.player.data.session.ListeningExchangeStore
import com.universalmusic.player.data.session.ListeningStore
import com.universalmusic.player.data.session.PeerListening
import com.universalmusic.player.data.session.PeerReceipt
import com.universalmusic.player.data.session.PortableListeningQueue
import com.universalmusic.player.data.local.LocalLibraryRootMode
import com.universalmusic.player.data.local.LocalLibraryScanConfig
import com.universalmusic.player.data.local.LocalMusicProvider
import com.universalmusic.player.data.local.cacheKey
import com.universalmusic.player.data.local.createLocalContentKeyReader
import com.universalmusic.player.data.local.createLocalEmbeddedArtworkExtractor
import com.universalmusic.player.data.local.createLocalTagReader
import com.universalmusic.player.data.local.isLocationInFolder
import com.universalmusic.player.domain.playback.ListeningNotReady
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlin.coroutines.EmptyCoroutineContext
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.settings.SettingsStore
import com.universalmusic.player.data.spotify.LastGoodDiscoverWeekly
import com.universalmusic.player.data.spotify.findDiscoverWeekly
import com.universalmusic.player.data.spotify.SpotifyLibraryRefresh
import com.universalmusic.player.data.spotify.SpotifyLibraryRepository
import com.universalmusic.player.data.spotify.parseSpotifyPlaylistId
import com.universalmusic.player.data.spotify.resolveDiscoverWeeklyCandidate
import com.universalmusic.player.data.spotify.SpotifyProvider
import com.universalmusic.player.data.youtube.YouTubeMusicProvider
import com.universalmusic.player.domain.continuation.SourceRadio
import com.universalmusic.player.domain.echo.EchoStatusSource
import com.universalmusic.player.domain.continuation.planSearchPlayback
import com.universalmusic.player.domain.failure.AppFailures
import com.universalmusic.player.domain.matching.DuplicateGroups
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.TrackMatcher
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.PlaylistTracksPage
import com.universalmusic.player.domain.model.ProviderEntityRef
import com.universalmusic.player.platform.isNetworkMetered
import com.universalmusic.player.platform.discoverWeeklySnapshotFile
import com.universalmusic.player.platform.fetchLibrespotDiscoverWeekly
import com.universalmusic.player.platform.requiresExplicitSpotifyDevice
import com.universalmusic.player.platform.SpotifyPlaybackController
import com.universalmusic.player.platform.createSpotifyWebPlaybackHost
import com.universalmusic.player.platform.createYouTubeAudioDownloader
import com.universalmusic.player.platform.audioPlayerInstalled
import com.universalmusic.player.platform.createYouTubeStreamResolver
import com.universalmusic.player.platform.createHeartedAudioCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.inAlbumOrder
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.domain.playback.FlushResult
import com.universalmusic.player.domain.playback.HandoffPeer
import com.universalmusic.player.domain.playback.ListeningHandoff
import com.universalmusic.player.domain.playback.ListenTracker
import com.universalmusic.player.domain.playback.RemotePlayerAdapter
import com.universalmusic.player.data.sync.RemoteLinkHost
import com.universalmusic.player.data.sync.listeningDeliveryTarget
import com.universalmusic.player.data.sync.openPairedRemoteLink
import com.universalmusic.player.domain.playback.NowPlayingRecorder
import com.universalmusic.player.domain.playback.SleepTimerController
import com.universalmusic.player.domain.provider.MusicProvider
import com.universalmusic.player.domain.search.UnifiedSearch
import com.universalmusic.player.data.sync.HomeLanSyncRole
import com.universalmusic.player.data.sync.HomeLanSyncService
import com.universalmusic.player.data.sync.HttpHomeLanSyncClient
import com.universalmusic.player.data.sync.basenameFromLocalLocation
import com.universalmusic.player.platform.createHomeLanSyncHub
import com.universalmusic.player.platform.createHomeLanVaultStore
import com.universalmusic.player.platform.createPinnedHomeLanHttpClient
import com.universalmusic.player.platform.platformDeviceIdentity
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.platform.homeLanDeviceName
import com.universalmusic.player.data.sync.HttpHomeLanPairingClient
import com.universalmusic.player.platform.homeLanHubPort
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.createHttpClient
import com.universalmusic.player.platform.logged
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.platform.createLocalLibraryScanCache
import com.universalmusic.player.platform.createLocalTrackSource
import com.universalmusic.player.platform.bindPlatformMediaControls
import com.universalmusic.player.platform.createMetadataArtworkCache
import com.universalmusic.player.platform.createPlaybackEngine
import com.universalmusic.player.platform.createSettingsStore
import com.universalmusic.player.platform.createListeningExchangeStore
import com.universalmusic.player.platform.createListeningStore
import com.universalmusic.player.platform.createPlayHistoryStore
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.createTokenStore
import com.universalmusic.player.platform.createUserLibraryStore
import com.universalmusic.player.platform.createKainosPlaylistStore
import com.universalmusic.player.platform.defaultLocalMusicFolder
import com.universalmusic.player.platform.loadAppConfig
import com.universalmusic.player.platform.pickMusicFolder
import com.universalmusic.player.platform.releaseMusicFolderAccess
import com.universalmusic.player.platform.supportsMusicFolderPicker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI actions that platform shells (keyboard shortcuts, media integrations) can request. */
enum class UiRequest {
    FOCUS_SEARCH,
    TOGGLE_QUEUE,
    DISMISS_OVERLAY,
    OPEN_NOW_PLAYING,
    /** Desktop type-to-search: open Library search and hand it [AppContainer.libraryTypeAhead]. */
    FOCUS_LIBRARY_SEARCH,
}

class AppContainer(
    httpClient: io.ktor.client.HttpClient? = null,
    private val startupMark: (String) -> Unit = {},
    /**
     * `--hub-only`: serve Home sync and nothing else. No media-key/MPRIS player, no restored
     * queue a media key could start invisibly, no hearted-audio downloads racing the GUI's.
     */
    private val hubOnly: Boolean = false,
    requireLocalHubOwnership: suspend () -> Unit = {},
) {
    val failures = AppFailures.open
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + AppFailures.handler)

    private val defaults: AppConfig = loadAppConfig()
    var config: AppConfig = defaults
        private set
    val http = httpClient ?: createHttpClient()
    init { startupMark("http_end") }
    val tokens = createTokenStore()
    val settingsStore: SettingsStore = createSettingsStore()
    val userLibraryStore: UserLibraryStore = createUserLibraryStore()
    val kainosPlaylistStore: KainosPlaylistStore = createKainosPlaylistStore()
    val listeningStore: ListeningStore = createListeningStore()
    val listeningHistory = ListeningHistory(createPlayHistoryStore(), scope, ::currentTimeMillis)
    private val foregroundHandoff = ForegroundHandoff { requestHandoff() }
    private val listeningExchange = PeerNotifyingExchangeStore(createListeningExchangeStore(), foregroundHandoff::onPeerChanged)

    init { startupMark("stores_end") }
    private val foreground = AppForegroundState()
    val metadataCache: MetadataArtworkCache = createMetadataArtworkCache()
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    private var favoriteAudioHook: ((Track, Boolean) -> Unit)? = null
    private var currentPlayingCanonicalId: () -> String? = { null }
    private fun protectedCacheOwners(): Set<String> =
        setOfNotNull(currentPlayingCanonicalId())
    val library: LibraryRepository = LibraryRepository(
        scope = scope,
        store = userLibraryStore,
        metadataCache = metadataCache,
        onFavoriteChanged = { track, nowFavorite -> favoriteAudioHook?.invoke(track, nowFavorite) },
        onHeartTapped = { track -> stations.onHeartTapped(track) },
        deviceIdProvider = { _settings.value.homeLanSyncDeviceId ?: "local" },
        localTrackCatalog = { local.libraryTracks.value },
    )
    val kainosPlaylists = KainosPlaylistRepository(
        scope = scope,
        store = kainosPlaylistStore,
        deviceIdProvider = { _settings.value.homeLanSyncDeviceId ?: "local" },
        localTrackCatalog = { local.libraryTracks.value },
    )
    val matcher = TrackMatcher()
    private val sampleUnavailable = MutableStateFlow(ProviderState.UNAVAILABLE)
    val local = LocalMusicProvider(
        source = createLocalTrackSource { localLibraryScanConfig() },
        cache = createLocalLibraryScanCache(),
        configKey = { localLibraryScanConfig().cacheKey() },
        embeddedArtwork = createLocalEmbeddedArtworkExtractor(),
        contentKeyReader = createLocalContentKeyReader(),
        tagReader = createLocalTagReader(),
        onAlbumsRekeyed = library::remapLocalAlbumPins,
    )
    /** Measured loudness of local and hearted-cache files, for levelling files without ReplayGain tags. */
    private val loudness = LoudnessRepository(createLoudnessStore())
    private val loudnessLoaded = scope.async {
        runCatching { loudness.load() }.logged("Loudness", "stored measurements could not be read")
    }
    private val loudnessPass = LocalLoudnessPass(createLocalLoudnessAnalyzer(), loudness)
    private var loudnessJob: Job? = null
    private val loudnessSync = object : LoudnessSyncPort {
        override fun export(deviceId: String) = loudness.export(deviceId, local.loudnessSubjects())
        override suspend fun import(remote: LoudnessSyncDocument): Int {
            loudnessLoaded.await()
            return loudness.import(remote, local.loudnessSubjects())
        }
    }
    /** Per-track EQ curves of local files: analysed on the desktop, edited in Now Playing, synced to the phone. */
    private val equalizer = EqualizerRepository(createEqStore())
    private val equalizerLoaded = scope.async {
        runCatching { equalizer.load() }.logged("Equalizer", "stored curves could not be read")
    }
    val backup = KainosBackupService(
        library, kainosPlaylists, { _settings.value }, { transform -> updateSettings(transform) },
        equalizer, equalizerSubjects = {
            equalizerLoaded.await()
            local.loudnessSubjects()
        },
    )
    private val eqPass = LocalEqPass(createLocalEqAnalyzer(), equalizer)
    private val eqSync = object : EqSyncPort {
        override fun export(deviceId: String) = equalizer.export(deviceId, local.loudnessSubjects())
        override suspend fun import(remote: EqSyncDocument): Int {
            equalizerLoaded.await()
            return equalizer.import(remote, local.loudnessSubjects())
        }
    }
    /** Tempo, energy, spectrum, waveform and ISRC of local files: measured where ffmpeg is, synced to the phone. */
    private val features = FeatureRepository(createFeatureStore())
    private val featuresLoaded = scope.async {
        runCatching { features.load() }.logged("Features", "stored analyses could not be read")
    }
    private val featurePass = LocalFeaturePass(createLocalFeatureAnalyzer(), features)
    private val featureSync = object : FeatureSyncPort {
        override fun export(deviceId: String) = features.export(deviceId, local.featureSubjects())
        override suspend fun import(remote: FeatureSyncDocument): Int {
            featuresLoaded.await()
            return features.import(remote, local.featureSubjects())
        }
    }
    private val _localLibraryMessage = MutableStateFlow<String?>(null)
    val localLibraryMessage: StateFlow<String?> = _localLibraryMessage.asStateFlow()
    private var localLibraryRefreshJob: Job? = null
    private val pickingMusicFolder = MutableStateFlow(false)
    private lateinit var spotifyProvider: SpotifyProvider
    val spotifyWebPlayback = createSpotifyWebPlaybackHost(
        tokenSupplier = { spotifyProvider.validAccessToken() },
    )
    val spotify = SpotifyProvider(
        http, tokens, config, webPlayback = spotifyWebPlayback,
        requireExplicitPlaybackDevice = requiresExplicitSpotifyDevice(),
        selectedPlaybackDeviceId = { _settings.value.spotifyPlaybackDeviceId },
    ).also {
        spotifyProvider = it
    }
    private val _sourceTools = MutableStateFlow(SourceTools())
    val sourceTools: StateFlow<SourceTools> = _sourceTools.asStateFlow()
    val youtubeStreams = createYouTubeStreamResolver()
    val youtube = YouTubeMusicProvider(http, config, youtubeStreams)
    private val heartedAudioCache = createHeartedAudioCache()
    val heartedAudio = HeartedAudioCacheService(
        scope = scope,
        cache = heartedAudioCache,
        downloader = createYouTubeAudioDownloader(youtubeStreams),
        youtubeSearch = { query -> youtube.search(query).tracks },
        matcher = matcher,
        meteredNetwork = ::isNetworkMetered,
        wifiOnly = { _settings.value.downloadOnWifiOnly },
        protectedOwners = { protectedCacheOwners() },
        onCached = { canonicalId, entry ->
            library.attachHeartedCacheSource(canonicalId, entry.toLocalPlaybackSource())
            measureCachedAudio(entry)
        },
        onRemoved = { canonicalId ->
            library.stripHeartedCacheSource(canonicalId)
        },
    ).also { service ->
        favoriteAudioHook = { track, nowFavorite ->
            if (nowFavorite) service.enqueue(track)
            else service.cancelAndRemove(track.canonicalId)
        }
    }
    private val cachedAudioCopies = CachedAudioCopies(heartedAudioCache, heartedAudio)
    val homeLanVault = createHomeLanVaultStore(
        vaultRootProvider = { _settings.value.homeLanSyncVaultFolder },
    )
    val homeLanSync: HomeLanSyncService = HomeLanSyncService(
        scope = scope,
        requireLocalHubOwnership = requireLocalHubOwnership,
        settings = { _settings.value },
        updateSettings = { transform -> updateSettings(transform) },
        library = library,
        playlists = kainosPlaylists,
        hubFactory = { config ->
            createHomeLanSyncHub(com.universalmusic.player.platform.HomeLanHubConfig(
                deviceId = config.deviceId,
                port = config.port,
                peers = config.peers,
                pairing = config.pairing,
                onHearts = { remote ->
                    library.awaitLoaded()
                    config.onHearts(remote)
                    rematchLocalHeartsByFileName()
                    library.exportHeartsSyncDocument()
                },
                onPlaylists = { remote ->
                    kainosPlaylists.awaitLoaded()
                    config.onPlaylists(remote)
                    rematchPlaylistLocalsByFileName()
                    kainosPlaylists.exportSyncDocument()
                },
                onHomePins = config.onHomePins?.let { mergePins ->
                    { remote ->
                        library.awaitLoaded()
                        kainosPlaylists.awaitLoaded()
                        mergePins(remote)
                    }
                },
                onLoudness = config.onLoudness?.let { exchange ->
                    { remote ->
                        loudnessLoaded.await()
                        exchange(remote)
                    }
                },
                onEq = config.onEq?.let { exchange ->
                    { remote ->
                        equalizerLoaded.await()
                        exchange(remote)
                    }
                },
                onFeatures = config.onFeatures?.let { exchange ->
                    { remote ->
                        featuresLoaded.await()
                        exchange(remote)
                    }
                },
                cachedAudio = config.cachedAudio,
                vault = config.vault,
                heartedVaultFileNames = config.heartedVaultFileNames,
                listening = config.listening,
                remote = remoteHost,
                guiPlayer = { remotePlayer.takeIf { guiPlayerEnabled.value } },
            ))
        },
        clientFactory = { peer ->
            HttpHomeLanSyncClient(peer, library, kainosPlaylists, createPinnedHomeLanHttpClient(peer.fingerprint))
        },
        pairingClientFactory = { endpoint, pin ->
            HttpHomeLanPairingClient(endpoint, createPinnedHomeLanHttpClient(pin))
        },
        identity = platformDeviceIdentity(),
        vaultStore = homeLanVault,
        cachedAudio = cachedAudioCopies,
        loudness = loudnessSync,
        eq = eqSync,
        features = featureSync,
        refreshLocalLibrary = { refreshLocalLibraryAndAwait() },
        rematchLocalHearts = { rematchLocalHeartsByFileName() },
        rematchPlaylistLocals = { rematchPlaylistLocalsByFileName() },
        hubPort = homeLanHubPort(),
        listening = listeningExchange,
        retryListeningInProcess = { foreground.isVisible || player.nowPlaying.value.isPlaying },
        isAppForeground = { foreground.isVisible },
        onForegroundListeningCompleted = foregroundHandoff::onExchangeCompleted,
        skipStore = createHomeSyncSkipStore(),
        lastLocalScanAtMs = { lastLocalScanAtMs },
    )
    init { startupMark("providers_end") }
    /** What the Echo gateway is playing; null on platforms with no source. Polls only while collected. */
    val echoStatus: EchoStatusSource? = echoStatusBaseUrl()?.let { EchoStatusPoller.http(scope, http, it) }
    val resolver = DefaultSourceResolver()
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    /** Liked Songs and playlists, saved on this device and refreshed from the Web API when it allows. */
    private val spotifyLibrary = SpotifyLibraryRepository(createSpotifyLibraryStore(), spotify, ::currentTimeMillis)
    val spotifyTracks: StateFlow<List<Track>> = spotifyLibrary.liked
    val spotifyPlaylists: StateFlow<List<Playlist>> = spotifyLibrary.playlists
    private val _spotifyLibrarySavedAtMs = MutableStateFlow<Long?>(null)

    /**
     * When Spotify last confirmed the Spotify library being shown, while the latest refresh could
     * not (offline or rate-limited); null once a refresh succeeds. The Library shows it quietly.
     */
    val spotifyLibrarySavedAtMs = _spotifyLibrarySavedAtMs.asStateFlow()
    private val _spotifyDiscoverWeekly = MutableStateFlow<Playlist?>(null)
    val spotifyDiscoverWeekly = _spotifyDiscoverWeekly.asStateFlow()
    private val lastGoodDiscoverWeekly = LastGoodDiscoverWeekly(discoverWeeklySnapshotFile(), ::currentTimeMillis)
    private val _spotifyLibraryError = MutableStateFlow<String?>(null)
    val spotifyLibraryError = _spotifyLibraryError.asStateFlow()
    private val _spotifyLibraryLoading = MutableStateFlow(false)
    val spotifyLibraryLoading = _spotifyLibraryLoading.asStateFlow()

    /**
     * Spotify and YouTube copies of songs listed from another source, which Library, Home and
     * favorites playback leave out while Settings → Library → Hide duplicates is on.
     */
    val duplicateGroups: StateFlow<DuplicateGroups> = combine(
        settings.map { it.libraryHideDuplicates }.distinctUntilChanged(),
        local.libraryTracks,
        library.savedTracks,
        spotifyTracks,
    ) { hide, localTracks, saved, liked ->
        if (hide) DuplicateTracks.group(localTracks + saved + liked) else DuplicateGroups.NONE
    }.stateIn(scope, SharingStarted.Eagerly, DuplicateGroups.NONE)
    private val libraryMutex = Mutex()

    /** Home's Smart mixes. A hub-only process shows no Home, so it builds none. */
    val smartMixes: StateFlow<List<SmartMix>?> = if (hubOnly) {
        MutableStateFlow(emptyList())
    } else {
        SmartMixFeed(
            local = local.libraryTracks,
            favorites = library.favoriteIds,
            remembered = library.savedTracks,
            liked = spotifyTracks,
            history = listeningHistory.history,
            readListens = listeningHistory::listens,
            clock = ::currentTimeMillis,
            scope = scope,
        ).mixes
    }

    /** Smart mix id to the day of the mix saved as a playlist, so Home marks only that day's mix saved. */
    val savedSmartMixes = MutableStateFlow(emptyMap<String, Long>())

    private val radioLibrary = RadioLibraryView(
        local = { local.libraryTracks.value },
        remembered = { library.savedTracks.value },
        spotifyLiked = { spotifyTracks.value },
        favorites = { library.favoriteIds.value },
        history = listeningHistory::current,
        listens = listeningHistory::listens,
        analyses = { features.rows.value },
        isrcOf = features::isrcOf,
        featuresOf = features::featuresOf,
    )
    private val stations: RadioStations = run {
        val lookups = RadioLookups(http, createRadioLookupCache())
        val signedIn = { spotify.state.value.let { it != ProviderState.AUTH_REQUIRED && it != ProviderState.NOT_CONFIGURED } }
        val spotifyFinder = SpotifyTrackFinder(
            lookups,
            // Not AVAILABLE: that comes from one check at launch, which a dead spot fails for good.
            isAvailable = signedIn,
            getTrack = { spotify.getTrack(it) },
            search = { spotify.search(it).tracks },
        )
        RadioStations(
            online = listOf(
                AccountRadioSource(
                    SpotifyRadioSource(lookups, spotifyFinder) { seed, exclude, limit -> spotify.radio(seed, exclude, limit) },
                    signedIn,
                ),
                YouTubeMusicSource(lookups),
                DeezerSource(lookups),
                ListenBrainzSource(lookups),
            ),
            finders = listOf(AccountTrackFinder(spotifyFinder, signedIn), YouTubeTrackFinder(lookups)),
            library = radioLibrary::read,
            forcedProvider = { _settings.value.toPlaybackPreferences().sourceSelection.forcedProvider },
            clock = ::currentTimeMillis,
            player = { player },
        )
    }

    val player: PlayerSession = PlayerSession(
        engine = createPlaybackEngine(SpotifyPlaybackController(
            spotify::startConnectPlayback, spotify::pauseConnectPlayback,
            spotify::resumeConnectPlayback, spotify::seekConnectPlayback,
            observe = spotify::observeConnectPlayback,
            receiverEvents = spotifyWebPlayback.receiverEvents,
            setVolume = spotify::setConnectVolume,
            resumeAt = spotify::resumeConnectPlayback,
            queueNext = spotifyWebPlayback::queueNextTrack,
            pauseForTransition = spotify::pauseConnectPlaybackForTransition,
        ), loudness = loudness, equalizer = equalizer),
        resolver = resolver,
        scope = scope,
        enrichSource = { track, source ->
            val provider = when (source.provider) {
                ProviderId.LOCAL -> local
                ProviderId.SPOTIFY -> spotify
                ProviderId.YOUTUBE_MUSIC -> youtube
                ProviderId.SAMPLE -> null
            }
            provider?.getStream(track) ?: source
        },
        isFavorite = library::isFavorite,
        prepareTrack = { heartedAudio.applyCacheToTrack(it) },
        confineTo = playbackDispatcher(),
        workContext = Dispatchers.Default,
        persistence = NowPlayingRecorder(
            store = PublicationNotifyingStore(listeningStore) { homeLanSync.requestListeningDelivery() },
            scope = scope,
        ),
        radioFor = { provider -> if (_settings.value.searchRadioEnabled) sourceRadio(provider) else null },
        stationFor = { spec -> stations.build(spec) },
    ).also {
        currentPlayingCanonicalId = { it.nowPlaying.value.track?.canonicalId }
    }
    init {
        scope.launch {
            val tracker = ListenTracker(::currentTimeMillis)
            player.nowPlaying.collect { state ->
                val listen = tracker.observe(state) ?: return@collect
                listeningHistory.record(listen)
                stations.onListenEnded(listen)
            }
        }
    }
    init {
        if (!hubOnly) scope.launch {
            equalizer.rows.collect { player.refreshEqualizer() }
        }
    }
    init { startupMark("player_end") }
    val sleepTimer = SleepTimerController(
        player = player,
        scope = scope,
    )
    val listeningHandoff = ListeningHandoff(listeningExchange, player, localTracks = { local.libraryTracks.value })

    /** Set only by a GUI entry point; a `--hub-only` process never lets remote devices see or drive its player. */
    private val guiPlayerEnabled = MutableStateFlow(false)
    private val remotePlayer = RemotePlayerAdapter(player, scope)
    private val remoteHost = RemoteLinkHost(hubName = ::homeLanDeviceName)
    val remoteControl = RemoteControl(
        scope = scope,
        settings = settings,
        isDesktop = platformLabel() == "Linux",
        host = remoteHost,
        player = remotePlayer,
        handoff = listeningHandoff,
        guiPlayer = guiPlayerEnabled,
        linkWanted = remoteLinkWanted(
            visible = foreground.visible,
            active = player.nowPlaying.map { it.isPlaying || it.buffering }.distinctUntilChanged(),
        ),
        clientTarget = {
            _settings.value.takeIf { _ready.value }
                ?.listeningDeliveryTarget(platformLabel() == "Linux", platformDeviceIdentity().fingerprint())
        },
        openLink = ::openPairedRemoteLink,
        onLinkConnected = { homeLanSync.requestListeningDelivery() },
        pressable = { foreground.isVisible },
    )
    private val handoffRequests = Channel<Unit>(Channel.CONFLATED)

    private val settingsUpdater = AppSettingsUpdater(scope, settingsStore, _settings, { applyProviderSettings(it) }) {
        player.updatePreferences(it.toPlaybackPreferences())
    }

    // A Channel keeps requests sent before Compose starts collecting. SharedFlow's
    // extraBufferCapacity only helps when a subscriber already exists.
    private val _uiRequests = Channel<UiRequest>(capacity = Channel.BUFFERED)
    val uiRequests: Flow<UiRequest> = _uiRequests.receiveAsFlow()

    /** True while any text field is focused; desktop shortcuts and type-to-search should no-op. */
    private val _textInputFocused = MutableStateFlow(false)
    val textInputFocused: StateFlow<Boolean> = _textInputFocused.asStateFlow()
    private val focusedTextInputs = mutableSetOf<Any>()

    /** Called by [com.universalmusic.player.ui.reportsTextInputFocus] on the UI thread. */
    fun setTextInputFocused(field: Any, focused: Boolean) {
        if (focused) focusedTextInputs += field else focusedTextInputs -= field
        _textInputFocused.value = focusedTextInputs.isNotEmpty()
    }

    /** Keystrokes typed while no field had focus, waiting for Library search to pick them up. */
    private val _libraryTypeAhead = MutableStateFlow("")
    val libraryTypeAhead: StateFlow<String> = _libraryTypeAhead.asStateFlow()

    fun typeAheadLibrarySearch(text: String) {
        if (text.isEmpty()) return
        _libraryTypeAhead.update { it + text }
        requestUi(UiRequest.FOCUS_LIBRARY_SEARCH)
    }

    fun consumeLibraryTypeAhead(): String = _libraryTypeAhead.getAndUpdate { "" }

    /** [offlineOnly] plays only the on-disk copies, so no entry can fall back to a stream. */
    fun playTracks(tracks: List<Track>, startIndex: Int = 0, offlineOnly: Boolean = false) {
        player.play(if (offlineOnly) offlineQueue(tracks, ::offlineTrack) else tracks, startIndex = startIndex)
    }

    /** The picked result keeps its source: that source's radio follows it, or its same-source results. */
    fun playSearchResults(tracks: List<Track>, startIndex: Int) {
        val plan = planSearchPlayback(tracks, startIndex, radioEnabled = _settings.value.searchRadioEnabled)
        player.play(plan.tracks, startIndex = plan.startIndex, continuation = plan.radio?.let(::sourceRadio))
    }

    /**
     * Start radio from a song, an album, a playlist or a past sitting: Universal Radio, whose songs
     * come from the listener's files, Spotify or YouTube. False when none of [seeds] can play.
     */
    fun startStation(seeds: List<Track>, title: String? = null): Boolean =
        stations.start(seeds.map(radioLibrary::withIsrc), title)

    /** Titles of stations that found no song at all. */
    val stationsWithoutSongs: SharedFlow<String> get() = stations.nothingFound

    fun setStationDials(dials: RadioDials) = stations.setDials(dials)

    internal val smartShufflePlan = combine(player.queueState, player.radio, player.station, features.rows) { queue, radio, station, _ ->
        if (radio != null || station != null) null else planSmartShuffle(queue, features::featuresOf)
    }.flowOn(Dispatchers.Default)

    /** The waveform of the local file at [location], as soon as it is analysed or synced. */
    fun waveformOf(location: String): Flow<Waveform?> = features.observe(location).map { it?.features?.waveform }

    /** Past listening sittings for Rewind, newest first, with the songs as the library has them now. */
    suspend fun pastSittings(): List<ListeningSitting> = withContext(Dispatchers.Default) {
        val catalog = (local.libraryTracks.value + library.savedTracks.value + spotifyTracks.value)
            .asReversed().associateBy { it.canonicalId }
        listeningSittings(listeningHistory.listens()).map { sitting ->
            sitting.copy(tracks = sitting.tracks.map { catalog[it.canonicalId] ?: it })
        }
    }

    private fun sourceRadio(provider: ProviderId) = SourceRadio(provider, fetch = { seed, exclude ->
        when (provider) {
            ProviderId.SPOTIFY -> spotify.radio(seed, exclude)
            ProviderId.YOUTUBE_MUSIC -> youtube.mix(seed)
            else -> error("$provider has no radio")
        }
    })

    fun clearPlaybackQueue() {
        player.clearQueue()
    }

    fun requestUi(request: UiRequest) {
        _uiRequests.trySend(request)
    }

    init {
        if (!hubOnly) {
            monitorDownloadConnectivity(scope, heartedAudio::notifyNetworkChanged)
            startupMark("mpris_begin")
            bindPlatformMediaControls(player, scope) { track ->
                library.toggleFavorite(track).also { player.syncFavorite(track.canonicalId, it) }
            }
            startupMark("mpris_end")
        }
        // The Now Playing / media-session heart follows the library, including hearts that
        // arrive from Home sync while the same track keeps playing.
        scope.launch {
            combine(
                player.nowPlaying.map { it.track?.canonicalId }.distinctUntilChanged(),
                library.favoriteIds,
            ) { id, favorites -> id to (id != null && id in favorites) }
                .collect { (id, favorite) -> if (id != null) player.syncFavorite(id, favorite) }
        }
        // Local track with no cover yet: pull the embedded picture and show it on Now Playing,
        // the queue row and the media session without waiting for the background pass.
        scope.launch {
            player.nowPlaying
                .map { it.track }
                .distinctUntilChangedBy { it?.canonicalId }
                .collectLatest { track ->
                    if (track == null || track.artwork != null) return@collectLatest
                    if (track.sourceFor(ProviderId.LOCAL) == null) return@collectLatest
                    val artwork = runCatching { local.resolveEmbeddedArtwork(track) }
                        .getOrElse { if (it is CancellationException) throw it else null }
                        ?: return@collectLatest
                    player.updateCurrentTrackArtwork(track.canonicalId, artwork)
                }
        }
        // Same for tags: a SAF file played before the background pass reached it.
        scope.launch {
            player.nowPlaying.map { it.track }.distinctUntilChangedBy { it?.canonicalId }
                .collectLatest { track ->
                    if (track == null) return@collectLatest
                    val tagged = runCatching { local.resolveTags(track) }
                        .getOrElse { if (it is CancellationException) throw it else null }
                        ?: return@collectLatest
                    player.updateCurrentTrackTags(tagged)
                }
        }
        scope.launch {
            combine(
                player.nowPlaying.map { it.track?.canonicalId }.distinctUntilChanged(),
                local.libraryTracks,
            ) { id, tracks -> tracks.firstOrNull { it.canonicalId == id } }
                .distinctUntilChanged()
                .collect { track ->
                    if (track != null && !local.needsTags(track)) player.updateCurrentTrackTags(track)
                }
        }
        scope.launch {
            AppFailures.reporting {
                val raw = settingsStore.read()
                val loaded = migrateLocalLibrarySettings(raw)
                if (loaded != raw) settingsStore.write(loaded)
                _settings.value = loaded
                homeLanSync.hydrateFromSettings(loaded)
                // A PC that syncs through another hub never starts its own at login. A hub-only
                // process in that state leaves its unit alone and exits (see runHubOnly).
                homeLanSync.reconcileHubAutostart(hubOnly)
                player.updatePreferences(loaded.toPlaybackPreferences())
                player.setVolume(loaded.playbackVolume)
                applyProviderSettings(loaded, clearSessionOnChange = false)
            }
            lastGoodDiscoverWeekly.fallback(spotify.currentUserId())?.let {
                _spotifyDiscoverWeekly.compareAndSet(null, it)
            }
            startupMark("library_load_begin")
            AppFailures.reporting { library.load(spotify.currentUserId()) }
            startupMark("library_load_end")
            AppFailures.reporting { hydrateSpotifyLibrary() }
            AppFailures.reporting { kainosPlaylists.load() }
            AppFailures.reporting { listeningHistory.load() }
            if (!hubOnly) {
                val favorites = library.favoriteIds.value
                val hearted = library.savedTracks.value.filter { it.canonicalId in favorites }
                heartedAudio.enqueueMissing(hearted)
            }
            AppFailures.reporting { local.hydrateFromCache() }
            refreshLocalLibrary()
            // Restore listening session paused; never auto-start audio after process death.
            // The GUI owns the session: a hub never restores or records it.
            if (!hubOnly) AppFailures.reporting { player.initializePersistence() }
            _ready.value = true
            foreground.onReady {
                foregroundHandoff.onForeground()
                homeLanSync.onAppForeground()
            }
            if (spotify.isAuthenticated()) refreshSpotifyLibrary(userAsked = false)
        }
        scope.launch {
            _ready.first { it }
            for (request in handoffRequests) runHandoff()
        }
        scope.launch {
            _ready.first { it }
            spotifyWebPlayback.state.collect { recheckSourceTools() }
        }
    }

    fun enableListeningHandoff() {
        foregroundHandoff.enable()
    }

    /** Lets paired devices show and control this process's player; only GUI entry points call it. */
    fun enableGuiPlayer() {
        guiPlayerEnabled.value = true
    }

    private fun requestHandoff() {
        if (foreground.isVisible) handoffRequests.trySend(Unit)
    }

    private suspend fun runHandoff() {
        val settings = _settings.value
        if (!settings.homeLanSyncEnabled) return
        val peers = (listOfNotNull(settings.homeLanSyncHub) + settings.homeLanSyncPeers)
            .map { HandoffPeer(it.deviceId, it.displayName) }
        listeningHandoff.run(peers)
    }

    private fun migrateLocalLibrarySettings(settings: AppSettings): AppSettings {
        if (settings.localMusicFolders.isNotEmpty() && !settings.localMusicFoldersConfigured) {
            return settings.copy(localMusicFoldersConfigured = true)
        }
        return settings
    }

    private fun localLibraryScanConfig(): LocalLibraryScanConfig {
        val settings = _settings.value
        return LocalLibraryScanConfig(
            mode = if (settings.localMusicFoldersConfigured) {
                LocalLibraryRootMode.EXPLICIT
            } else {
                LocalLibraryRootMode.USE_DEFAULTS
            },
            folders = settings.localMusicFolders,
            includeMediaStore = settings.includeMediaStoreLibrary,
        )
    }

    /** Global Search providers: Spotify and YouTube only (Library keeps local search). */
    fun providersForSearch(): List<MusicProvider> = buildList {
        if (spotify.state.value != ProviderState.NOT_CONFIGURED) add(spotify)
        if (youtube.state.value != ProviderState.NOT_CONFIGURED) add(youtube)
    }

    fun unifiedSearch(): UnifiedSearch = UnifiedSearch(providersForSearch(), matcher)

    fun searchProvidersConfigured(): Boolean = providersForSearch().isNotEmpty()

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsUpdater.update(transform)

    private suspend fun applyProviderSettings(settings: AppSettings, clearSessionOnChange: Boolean = true) {
        val next = defaults.copy(
            spotifyClientId = settings.spotifyClientId?.takeIf { it.isNotBlank() } ?: defaults.spotifyClientId,
            youtubeDataApiKey = settings.youtubeDataApiKey?.takeIf { it.isNotBlank() } ?: defaults.youtubeDataApiKey,
        )
        config = next
        youtube.updateConfig(next)
        // The saved library goes with the session. A launch keeps both, even though its saved
        // Client ID differs from the built-in default it starts from.
        if (spotify.updateConfig(next, clearSessionOnChange)) clearSpotifyLibrary()
    }

    suspend fun disconnectSpotify() {
        lastGoodDiscoverWeekly.clear()
        spotify.logout()
        updateSettings { it.copy(spotifyPlaybackDeviceId = null, spotifyPlaybackDeviceName = null) }
        clearSpotifyLibrary()
        library.setSpotifyAccountId(null)
    }

    private suspend fun clearSpotifyLibrary() {
        _spotifyDiscoverWeekly.value = null
        _spotifyLibraryError.value = null
        _spotifyLibrarySavedAtMs.value = null
        AppFailures.reporting { spotifyLibrary.clear() }
    }

    /**
     * Shows the Spotify library saved for this account before any network call. The account is the
     * signed-in one, or offline the one the hearts were last scoped to; with no Spotify session
     * nothing is shown.
     */
    private suspend fun hydrateSpotifyLibrary() {
        if (tokens.read(ProviderId.SPOTIFY) == null) return
        val account = spotify.currentUserId() ?: library.currentSpotifyAccountId ?: return
        if (spotifyLibrary.hydrate(account)) _spotifyLibrarySavedAtMs.value = spotifyLibrary.confirmedAtMs
    }

    suspend fun clearMetadataArtworkCache(): MetadataCacheStats {
        metadataCache.clear()
        return metadataCache.stats()
    }

    suspend fun metadataCacheStats(): MetadataCacheStats = metadataCache.stats()

    suspend fun clearHeartedAudioCache(): HeartedAudioCacheStats {
        val before = heartedAudio.stats()
        heartedAudio.clear(hearted = library.favoriteIds.value)
        library.favoriteIds.value.forEach { library.stripHeartedCacheSource(it) }
        return before
    }

    suspend fun heartedAudioCacheStats(): HeartedAudioCacheStats = heartedAudio.stats()

    /** Restores [file], then maps its portable local hearts and playlist entries onto files in the library. */
    suspend fun restoreBackup(file: KainosBackupFile): BackupRestoreCounts {
        val counts = backup.restore(file)
        if (counts.equalizerEditsMerged > 0) player.refreshEqualizer()
        rematchLocalHeartsByFileName()
        rematchPlaylistLocalsByFileName()
        return counts
    }

    fun trackAvailability(track: Track) = heartedAudio.availabilityFor(track)

    internal suspend fun availableDownloads(): List<HeartedAudioCacheEntry> =
        heartedAudioCache.allEntries().filter { heartedAudioCache.fileExists(it.localUri) }

    /** [track] with its cached audio attached and every stream removed, or null when it needs network. */
    fun offlineTrack(track: Track): Track? = heartedAudio.applyCacheToTrack(track).offlineOnly()

    fun retryHeartedDownload(canonicalId: String) = heartedAudio.retry(canonicalId)

    /** Downloads → Remove: the heart stays and the audio stays off until [downloadHeartedTrack]. */
    fun removeHeartedDownload(canonicalId: String) = heartedAudio.removeAndKeepOff(canonicalId)

    fun downloadHeartedTrack(canonicalId: String) = heartedAudio.download(canonicalId)

    fun setDownloadOnWifiOnly(enabled: Boolean) {
        scope.launch {
            updateSettings { it.copy(downloadOnWifiOnly = enabled) }
            heartedAudio.notifyNetworkChanged()
        }
    }

    fun setHeartedDownloadPinned(canonicalId: String, pinned: Boolean) =
        heartedAudio.setPinned(canonicalId, pinned)

    fun setYouTubeMatchOverride(track: Track, youtubeVideoId: String) =
        heartedAudio.setYouTubeMatchOverride(track, youtubeVideoId)

    fun clearYouTubeMatchOverride(track: Track) =
        heartedAudio.clearYouTubeMatchOverride(track)

    suspend fun searchYouTubeMatchCandidates(track: Track, query: String? = null) =
        heartedAudio.searchMatchCandidates(track, query)

    suspend fun youTubeMatchOverride(canonicalId: String): String? =
        heartedAudio.matchOverride(canonicalId)

    /** The Library's refresh: shows progress even over the saved library. */
    suspend fun refreshSpotifyLibrary() = refreshSpotifyLibrary(userAsked = true)

    /**
     * Refreshes the saved Spotify library: only new Liked Songs and changed playlists are read, then
     * the songs of changed playlists in the background, after this returns. A failure while a saved library is shown
     * keeps it, with its age instead of an error; Spotify's Retry-After is waited out.
     */
    private suspend fun refreshSpotifyLibrary(userAsked: Boolean) {
        val playlistsRefreshed = libraryMutex.withLock {
            var refreshed = false
            _spotifyLibraryLoading.value = userAsked || !spotifyLibrary.hasLibrary
            _spotifyLibraryError.value = null
            try {
                val account = spotify.currentUserId()
                account?.let { library.setSpotifyAccountId(it) }
                if (spotify.isAuthenticated() || spotify.state.value == ProviderState.RATE_LIMITED) {
                    val result = spotifyLibrary.refresh(account)
                    if (result.playlists.isSuccess) {
                        refreshed = true
                        _spotifyDiscoverWeekly.value = resolveDiscoverWeekly(spotifyLibrary.playlists.value)
                    }
                    reportSpotifyRefresh(result)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (spotifyLibrary.hasLibrary) {
                    _spotifyLibrarySavedAtMs.value = spotifyLibrary.confirmedAtMs
                } else {
                    _spotifyLibraryError.value = spotifyLibraryFailureMessage(
                        sections = listOf("library"),
                        failureText = failure.message.orEmpty(),
                        wholeLibrary = true,
                    )
                }
            } finally {
                _spotifyLibraryLoading.value = false
            }
            refreshed
        }
        if (!playlistsRefreshed) return
        // In the background: a first pass reads every playlist, and Settings' connect, Android's
        // sign-in callback and pull-to-refresh must not wait for it.
        scope.launch {
            runCatching { spotifyLibrary.syncPlaylistSongs() }
                .onFailure { if (it is CancellationException) throw it }
                .logged("Spotify", "playlist songs refresh failed")
        }
    }

    /** A section that failed but has a saved copy shows that copy's age; one with nothing to show is an error. */
    private fun reportSpotifyRefresh(result: SpotifyLibraryRefresh) {
        if (result.succeeded) {
            _spotifyLibrarySavedAtMs.value = null
            return
        }
        val unsaved = buildList {
            if (result.liked.isFailure && spotifyTracks.value.isEmpty()) add("liked songs" to result.liked)
            if (result.playlists.isFailure && spotifyPlaylists.value.isEmpty()) add("playlists" to result.playlists)
        }
        _spotifyLibrarySavedAtMs.value = spotifyLibrary.confirmedAtMs.takeIf { spotifyLibrary.hasLibrary }
        if (unsaved.isEmpty()) return
        val failureText = unsaved.mapNotNull { it.second.exceptionOrNull()?.message }.joinToString(" ")
        val failedSections = unsaved.map { it.first }
        _spotifyLibraryError.value = spotifyLibraryFailureMessage(
            sections = failedSections,
            failureText = failureText,
            wholeLibrary = failedSections.size == 2,
        )
    }

    private fun spotifyLibraryFailureMessage(
        sections: List<String>,
        failureText: String,
        wholeLibrary: Boolean = false,
    ): String {
        val lower = failureText.lowercase()
        val rateLimited = "429" in lower ||
            "rate" in lower ||
            "quota" in lower ||
            spotify.state.value == ProviderState.RATE_LIMITED
        if (rateLimited) {
            return "Spotify is rate-limiting right now. Wait a few minutes, then refresh once. Spamming refresh makes it worse."
        }
        return if (wholeLibrary) {
            "Could not load your Spotify library. Check your connection and Spotify access, then refresh once."
        } else {
            "Could not load Spotify ${sections.joinToString(" and ")}. Successfully loaded sections are still available. Wait a bit, then refresh once."
        }
    }

    /**
     * Resolve Discover Weekly via librespot (algorithmic ids) first, then the last list that
     * loaded (so a failed refresh keeps the shelf), then a user-library playlist named Discover
     * Weekly. Never use Web API search copies.
     */
    private suspend fun resolveDiscoverWeekly(playlists: List<Playlist>): Playlist? {
        val revision = lastGoodDiscoverWeekly.revision
        val accountId = spotify.currentUserId()
        val configuredId = parseSpotifyPlaylistId(_settings.value.spotifyDiscoverWeeklyPlaylistId.orEmpty())
        val candidateId = resolveDiscoverWeeklyCandidate(playlists, configuredId)
        val fromLibrespot = runCatching { fetchLibrespotDiscoverWeekly(candidateId) }
            .logged("Spotify", "Discover Weekly lookup failed").getOrNull()
        if (revision != lastGoodDiscoverWeekly.revision || accountId != spotify.currentUserId()) return null
        if (fromLibrespot != null && fromLibrespot.tracks.isNotEmpty()) {
            val remembered = lastGoodDiscoverWeekly.remember(fromLibrespot, accountId, revision)
            return remembered.takeIf { revision == lastGoodDiscoverWeekly.revision && accountId == spotify.currentUserId() }
        }
        val fallback = lastGoodDiscoverWeekly.fallback(accountId) ?: fromLibrespot ?: findDiscoverWeekly(playlists)
        return fallback.takeIf { revision == lastGoodDiscoverWeekly.revision && accountId == spotify.currentUserId() }
    }

    /** Load full track list for a Spotify playlist and return playable tracks. */
    suspend fun loadSpotifyPlaylistTracks(playlistId: String): List<Track> {
        val id = playlistId.trim()
        require(id.isNotEmpty()) { "Playlist id is required" }
        val cached = _spotifyDiscoverWeekly.value
        if (cached?.source?.providerEntityId == id && cached.tracks.isNotEmpty()) {
            return cached.tracks
        }
        val saved = savedSpotifyPlaylistSongs(id)
        if (saved != null && saved.current) return saved.tracks
        val webTracks = runCatching { spotify.getPlaylistTracks(id) }.logged("Spotify", "playlist load failed")
        webTracks.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
            AppFailures.reporting { spotifyLibrary.rememberPlaylistSongs(id, it) }
            return it
        }
        // Offline or rate-limited: an older copy of the playlist beats no playlist.
        saved?.let { return it.tracks }
        val revision = lastGoodDiscoverWeekly.revision
        val accountId = spotify.currentUserId()
        val fromLibrespot = runCatching { fetchLibrespotDiscoverWeekly(id) }
            .logged("Spotify", "playlist load through librespot failed").getOrNull()
        if (fromLibrespot != null && fromLibrespot.tracks.isNotEmpty()) {
            val configured = parseSpotifyPlaylistId(_settings.value.spotifyDiscoverWeeklyPlaylistId.orEmpty())
            if ((cached?.source?.providerEntityId == id || configured == id) &&
                revision == lastGoodDiscoverWeekly.revision && accountId == spotify.currentUserId()
            ) {
                val remembered = lastGoodDiscoverWeekly.remember(fromLibrespot, accountId, revision)
                if (revision == lastGoodDiscoverWeekly.revision) _spotifyDiscoverWeekly.value = remembered
            }
            return fromLibrespot.tracks
        }
        return webTracks.getOrThrow()
    }

    /** Saved songs of a library playlist, when there are any to show. */
    private suspend fun savedSpotifyPlaylistSongs(playlistId: String) =
        runCatching { spotifyLibrary.savedPlaylistSongs(playlistId) }
            .onFailure { if (it is CancellationException) throw it }
            .logged("Spotify", "saved playlist read failed")
            .getOrNull()
            ?.takeIf { it.tracks.isNotEmpty() }

    /**
     * One page of a Spotify or YouTube playlist opened from Search; [cursor] is null for the first page.
     * Spotify playlists the Web API refuses (its own editorial and algorithmic lists) fall back to
     * librespot on the first page, which returns every song at once.
     */
    suspend fun loadProviderPlaylistPage(source: ProviderEntityRef, cursor: String?): PlaylistTracksPage =
        when (source.provider) {
            ProviderId.YOUTUBE_MUSIC -> youtube.getPlaylistTracksPage(source.providerEntityId, cursor)
            ProviderId.SPOTIFY -> {
                // A library playlist opens from its saved songs; a changed one reads Spotify first.
                val saved = if (cursor == null) savedSpotifyPlaylistSongs(source.providerEntityId) else null
                if (saved != null && saved.current) {
                    return PlaylistTracksPage(saved.tracks, next = null, total = saved.tracks.size)
                }
                val web = runCatching { spotify.getPlaylistTracksPage(source.providerEntityId, cursor) }
                    .onFailure { if (it is CancellationException) throw it }
                    .logged("Spotify", "playlist page load failed")
                val page = web.getOrNull()
                if (page == null && saved != null) {
                    PlaylistTracksPage(saved.tracks, next = null, total = saved.tracks.size)
                } else if (cursor != null || (page != null && page.tracks.isNotEmpty())) {
                    web.getOrThrow()
                } else {
                    val whole = runCatching { fetchLibrespotDiscoverWeekly(source.providerEntityId) }
                        .onFailure { if (it is CancellationException) throw it }
                        .logged("Spotify", "playlist load through librespot failed").getOrNull()
                    whole?.tracks?.takeIf { it.isNotEmpty() }
                        ?.let { PlaylistTracksPage(it, next = null, total = it.size) }
                        ?: web.getOrThrow()
                }
            }
            else -> error("${source.provider.displayName} playlists do not open in Kainos")
        }

    private var volumePersistJob: Job? = null

    /** Applies volume immediately; the durable setting is written once the wheel/slider settles. */
    fun setPlaybackVolume(volume: Float) {
        val next = volume.coerceIn(0f, 1f)
        player.setVolume(next)
        volumePersistJob?.cancel()
        volumePersistJob = scope.launch {
            delay(VOLUME_PERSIST_DEBOUNCE_MS)
            updateSettings { it.copy(playbackVolume = next) }
        }
    }

    fun onAppForeground() {
        heartedAudio.setForeground(true)
        heartedAudio.notifyNetworkChanged()
        foregroundHandoff.onForeground()
        foreground.isVisible = true
        remoteControl.onAppVisible()
        if (_ready.value) homeLanSync.onAppForeground()
    }

    /**
     * A desktop that syncs through another hub treats its window gaining focus as the phone treats
     * a resume: the throttled foreground sync runs. A PC that is the hub has nothing to pull.
     */
    fun onDesktopWindowFocused() {
        if (_ready.value && _settings.value.homeLanSyncRole == HomeLanSyncRole.CLIENT) homeLanSync.onAppForeground()
    }

    suspend fun onAppBackground() {
        heartedAudio.setForeground(false)
        foreground.isVisible = false
        flushListeningSession()
        homeLanSync.scheduleListeningDeliveryIfPending()
    }

    /** Write the listening session now (app exit / backgrounding) instead of waiting for the next checkpoint. */
    suspend fun flushListeningSession() {
        AppFailures.reporting { library.flush() }
        AppFailures.reporting { kainosPlaylists.flush() }
        when (val result = player.flushPersistence()) {
            is FlushResult.Committed -> result.exportUnavailable?.let {
                PlaybackTrace.log("Recorder", "flushed; local listening export unavailable: $it")
            }
            is FlushResult.Failed -> when (result.cause) {
                is ListeningNotReady -> PlaybackTrace.log("Recorder", "flush skipped: startup restore still running")
                else -> AppFailures.report(result.cause)
            }
        }
    }

    fun refreshLocalLibrary() {
        localLibraryRefreshJob?.cancel()
        localLibraryRefreshJob = scope.launch {
            refreshLocalLibraryAndAwait()
        }
    }

    /** When a local library scan last finished; Home sync skips its rescan while this is recent. */
    @kotlin.concurrent.Volatile
    private var lastLocalScanAtMs: Long? = null

    suspend fun refreshLocalLibraryAndAwait() {
        loudnessJob?.cancel()
        _localLibraryMessage.value = null
        runCatching { local.refresh() }
            .onSuccess {
                lastLocalScanAtMs = currentTimeMillis()
                local.lastScanStats?.let { stats ->
                    _localLibraryMessage.value =
                        "Library updated · ${stats.trackCount} tracks · ${stats.probed} read · " +
                        "${stats.reused} unchanged · ${stats.elapsedMs} ms"
                }
            }
            .onFailure { failure ->
                if (failure is CancellationException) throw failure
                _localLibraryMessage.value = failure.message ?: "Local library scan failed"
            }
        runCatching { local.enrichContentKeys() }.logged("Local", "content key pass failed")
        runCatching { local.enrichTags() }.logged("Local", "tag pass failed")
        runCatching { local.enrichEmbeddedArtwork() }.logged("Local", "embedded artwork pass failed")
        startAnalysisPasses()
    }

    /**
     * Measures new and changed library files in the background (desktop; a phone gets the PC's
     * values over Home sync): loudness, then each local file's EQ curve, then the analysis radio and
     * the seek bar use, one after the other so only one ffmpeg runs. Its own job, so a scan never waits for it; a newer scan restarts it.
     */
    private fun startAnalysisPasses() {
        loudnessJob?.cancel()
        loudnessJob = scope.launch(Dispatchers.Default) {
            loudnessLoaded.await()
            runCatching {
                val cached = heartedAudioCache.allEntries().map { entry ->
                    LoudnessSubject(entry.localUri, entry.sizeBytes.takeIf { it > 0 }, entry.downloadedAtMs.takeIf { it > 0 })
                }
                loudnessPass.run(local.loudnessSubjects() + cached)
            }.logged("Loudness", "loudness pass failed")
            equalizerLoaded.await()
            runCatching { eqPass.run(local.loudnessSubjects()) }.logged("Equalizer", "EQ pass failed")
            featuresLoaded.await()
            runCatching { featurePass.run(local.loudnessSubjects()) }.logged("Features", "analysis pass failed")
        }
    }

    /** How many local library files EQ analysis has reached (analysed here or received from the PC), of how many. */
    val equalizerProgress: StateFlow<Pair<Int, Int>> = combine(equalizer.rows, local.libraryTracks) { _, tracks ->
        val subjects = local.loudnessSubjects()
        equalizer.analysedCount(subjects) to subjects.size
    }.stateIn(scope, SharingStarted.Eagerly, 0 to 0)

    /** The EQ of the local file at [location], as it changes. */
    fun trackEqualizer(location: String): Flow<TrackEq?> = equalizer.observe(location)

    /** Hears [curve] on the playing file now without saving it, as while a slider is dragged. */
    fun previewEqualizer(location: String, curve: EqCurve) {
        equalizer.preview(location, curve)
        player.refreshEqualizer()
    }

    /** Saves the user's curve for [location] (null resets to auto) and applies it if that file is playing. */
    fun saveEqualizer(location: String, curve: EqCurve?): Job {
        val sequence = equalizer.nextEditSequence()
        val editedAtMs = currentTimeMillis()
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            equalizerLoaded.await()
            runCatching { equalizer.edit(location, curve, editedAtMs, sequence) }.logged("Equalizer", "curve could not be saved")
            player.refreshEqualizer()
        }
    }

    /** A hearted download just finished: measure it, keyed by its cache entry. */
    private fun measureCachedAudio(entry: HeartedAudioCacheEntry) {
        scope.launch(Dispatchers.Default) {
            loudnessLoaded.await()
            val subject = LoudnessSubject(entry.localUri, entry.sizeBytes.takeIf { it > 0 }, entry.downloadedAtMs.takeIf { it > 0 })
            runCatching { loudnessPass.measure(subject) }.logged("Loudness", "cached audio measurement failed")
        }
    }

    /**
     * After heart/vault sync: map portable localfile: hearts onto unique same-basename
     * library tracks, and re-heart local: favorites whose path went missing.
     */
    private suspend fun rematchLocalHeartsByFileName(): Int {
        val localTracks = local.libraryTracks.value
        val byName = localTracks.mapNotNull { track ->
            val url = (track.sourceFor(ProviderId.LOCAL)?.handle as? PlaybackHandle.Url)?.url
                ?: return@mapNotNull null
            val name = basenameFromLocalLocation(url) ?: return@mapNotNull null
            name to track
        }.groupBy({ it.first }, { it.second })
        val unique = byName.mapNotNull { (name, tracks) ->
            tracks.singleOrNull()?.let { name to it }
        }.toMap()

        return library.rematchPortableLocalFileHearts(unique, localTracks)
    }

    private suspend fun rematchPlaylistLocalsByFileName(): Int {
        val localTracks = local.libraryTracks.value
        val byName = localTracks.mapNotNull { track ->
            val url = (track.sourceFor(ProviderId.LOCAL)?.handle as? PlaybackHandle.Url)?.url
                ?: return@mapNotNull null
            val name = basenameFromLocalLocation(url) ?: return@mapNotNull null
            name to track
        }.groupBy({ it.first }, { it.second })
        val unique = byName.mapNotNull { (name, tracks) ->
            tracks.singleOrNull()?.let { name to it }
        }.toMap()
        return kainosPlaylists.rematchPortableLocalFileEntries(unique, localTracks)
    }

    fun playKainosPlaylist(playlistId: String): Boolean {
        val tracks = kainosPlaylists.tracksForPlayback(playlistId)
        if (tracks.isEmpty()) return false
        playTracks(tracks, startIndex = 0)
        return true
    }

    /** A song Library lists (local file, remembered or Spotify Liked) by its canonical id. */
    fun catalogTrack(canonicalId: String): Track? =
        local.libraryTracks.value.firstOrNull { it.canonicalId == canonicalId }
            ?: library.savedTracks.value.firstOrNull { it.canonicalId == canonicalId }
            ?: spotifyTracks.value.firstOrNull { it.canonicalId == canonicalId }

    /** App-hearted tracks from remembered + local + Spotify liked, ordered for Play favorites. */
    fun resolveFavoriteTracks(): List<Track> {
        val favoriteIds = library.favoriteIds.value
        if (favoriteIds.isEmpty()) return emptyList()
        val catalog = (
            local.libraryTracks.value +
                library.savedTracks.value +
                spotifyTracks.value
            ).distinctBy { it.canonicalId }
        val byId = catalog.associateBy { it.canonicalId }
        // A heart on a hidden copy plays the copy Library shows, once.
        val duplicates = duplicateGroups.value
        return favoriteIds.map(duplicates::keeper).distinct().mapNotNull { byId[it] }
    }

    /** [shuffle] turns shuffle on before the queue builds, so the fresh order starts with the first heart. */
    fun playFavorites(shuffle: Boolean = false): Boolean {
        val tracks = resolveFavoriteTracks()
        if (tracks.isEmpty()) return false
        if (shuffle && !player.queueState.value.shuffle) player.toggleShuffle()
        playTracks(tracks, startIndex = 0)
        return true
    }

    fun playAlbumById(albumCanonicalId: String): Boolean {
        val tracks = local.libraryTracks.value.filter { it.album?.canonicalId == albumCanonicalId }.inAlbumOrder()
        if (tracks.isEmpty()) return false
        playTracks(tracks, startIndex = 0)
        return true
    }

    fun playLocalFolder(folder: String): Boolean {
        val tracks = tracksInLocalFolder(folder)
        if (tracks.isEmpty()) return false
        playTracks(tracks, startIndex = 0)
        return true
    }

    fun tracksInLocalFolder(folder: String): List<Track> {
        if (folder.isBlank()) return emptyList()
        return local.libraryTracks.value.filter { track ->
            val location = (track.sourceFor(ProviderId.LOCAL)?.handle as? PlaybackHandle.Url)?.url
                ?: return@filter false
            isLocationInFolder(location, folder)
        }
    }

    fun hasRestorableSession(): Boolean =
        player.nowPlaying.value.track != null ||
            player.queueState.value.items.isNotEmpty()

    fun resumeListening() {
        if (player.nowPlaying.value.track == null && player.queueState.value.items.isEmpty()) return
        if (player.nowPlaying.value.isPlaying) return
        player.playTransport()
    }

    fun setHomeLanVaultFolder(folder: String?) {
        scope.launch {
            updateSettings { it.copy(homeLanSyncVaultFolder = folder) }
        }
    }

    fun setHomeLanHubAutostartEnabled(enabled: Boolean) {
        scope.launch {
            homeLanSync.setHubAutostartEnabled(enabled)
        }
    }

    fun pickHomeLanVaultFolder() {
        if (!supportsMusicFolderPicker()) return
        scope.launch {
            val picked = pickMusicFolder() ?: return@launch
            updateSettings { current ->
                val base = when {
                    current.localMusicFoldersConfigured -> current.localMusicFolders
                    // A default folder that gave us nothing should not linger beside the listener's choice.
                    local.libraryTracks.value.isEmpty() -> emptyList()
                    else -> listOfNotNull(defaultLocalMusicFolder().takeIf { it.isNotBlank() })
                }
                val nextFolders = (base + picked).distinct()
                current.copy(
                    localMusicFoldersConfigured = true,
                    localMusicFolders = nextFolders,
                    homeLanSyncVaultFolder = picked,
                    includeMediaStoreLibrary = if (
                        !current.localMusicFoldersConfigured || current.localMusicFolders.isEmpty()
                    ) {
                        false
                    } else {
                        current.includeMediaStoreLibrary
                    },
                )
            }
            refreshLocalLibrary()
        }
    }

    /** Folders currently shown in Settings (configured list, or platform default when not configured). */
    fun effectiveLocalMusicFolders(): List<String> {
        val settings = _settings.value
        if (settings.localMusicFoldersConfigured) return settings.localMusicFolders
        return listOfNotNull(defaultLocalMusicFolder().takeIf { it.isNotBlank() })
    }

    /** The listener can install a tool while the app runs, so this runs again on request. */
    fun recheckSourceTools() {
        scope.launch(Dispatchers.IO) {
            // NewPipe initialises on first probe; that cost must stay out of cold start.
            _ready.first { it }
            _sourceTools.value = SourceTools(
                audioPlayer = audioPlayerInstalled(),
                youtubeExtractor = youtubeStreams.isAvailable(),
                spotifyReceiver = spotifyWebPlayback.receiverSetup(),
            )
        }
    }

    fun addLocalMusicFolderFromPicker() {
        if (!supportsMusicFolderPicker() || !pickingMusicFolder.compareAndSet(false, true)) return
        scope.launch {
            val picked = try {
                pickMusicFolder()
            } finally {
                pickingMusicFolder.value = false
            } ?: return@launch
            updateSettings { current ->
                val base = when {
                    current.localMusicFoldersConfigured -> current.localMusicFolders
                    // A default folder that gave us nothing should not linger beside the listener's choice.
                    local.libraryTracks.value.isEmpty() -> emptyList()
                    else -> listOfNotNull(defaultLocalMusicFolder().takeIf { it.isNotBlank() })
                }
                val nextFolders = (base + picked).distinct()
                val firstExplicitRoot = !current.localMusicFoldersConfigured ||
                    current.localMusicFolders.isEmpty()
                current.copy(
                    localMusicFoldersConfigured = true,
                    localMusicFolders = nextFolders,
                    // Custom SAF folders should not be drowned by the full device MediaStore index.
                    includeMediaStoreLibrary = if (firstExplicitRoot) false else current.includeMediaStoreLibrary,
                )
            }
            refreshLocalLibrary()
        }
    }

    fun removeLocalMusicFolder(path: String) {
        scope.launch {
            releaseMusicFolderAccess(path)
            updateSettings { current ->
                val base = if (current.localMusicFoldersConfigured) {
                    current.localMusicFolders
                } else {
                    listOfNotNull(defaultLocalMusicFolder().takeIf { it.isNotBlank() })
                }
                current.copy(
                    localMusicFoldersConfigured = true,
                    localMusicFolders = base.filterNot { it == path },
                )
            }
            refreshLocalLibrary()
        }
    }

    fun setIncludeMediaStoreLibrary(include: Boolean) {
        scope.launch {
            updateSettings { it.copy(includeMediaStoreLibrary = include) }
            refreshLocalLibrary()
        }
    }

    fun providerState(id: ProviderId): StateFlow<ProviderState> = when (id) {
        ProviderId.LOCAL -> local.state
        ProviderId.SPOTIFY -> spotify.state
        ProviderId.YOUTUBE_MUSIC -> youtube.state
        ProviderId.SAMPLE -> sampleUnavailable
    }
}

private const val VOLUME_PERSIST_DEBOUNCE_MS = 400L

internal class PeerNotifyingExchangeStore(
    private val inner: ListeningExchangeStore,
    private val onPeerChanged: () -> Unit,
) : ListeningExchangeStore by inner {
    override suspend fun receivePeer(peer: PeerListening): PeerReceipt =
        inner.receivePeer(peer).also { if (it.stored) onPeerChanged() }

    override suspend fun attachPeerQueue(deviceId: String, queue: PortableListeningQueue): Boolean =
        inner.attachPeerQueue(deviceId, queue).also { if (it) onPeerChanged() }
}

private class PublicationNotifyingStore(
    private val inner: ListeningStore,
    private val onPublished: () -> Unit,
) : ListeningStore by inner {
    override suspend fun commit(commit: ListeningCommit) {
        inner.commit(commit)
        if (commit.local != null) onPublished()
    }
}

/**
 * Thread that owns [PlayerSession] state: the platform UI thread when there is one (Android main
 * looper, Swing EDT), so UI calls stay synchronous; otherwise a single serialized worker.
 */
private fun playbackDispatcher(): CoroutineDispatcher =
    runCatching { Dispatchers.Main.immediate.also { it.isDispatchNeeded(EmptyCoroutineContext) } }
        .getOrElse { Dispatchers.Default.limitedParallelism(1) }

lateinit var appContainer: AppContainer

fun ensureAppContainer(
    httpClient: io.ktor.client.HttpClient? = null,
    hubOnly: Boolean = false,
    requireLocalHubOwnership: suspend () -> Unit = {},
    startupMark: (String) -> Unit = {},
): AppContainer {
    if (!::appContainer.isInitialized) {
        appContainer = AppContainer(httpClient, startupMark, hubOnly, requireLocalHubOwnership)
    }
    return appContainer
}
