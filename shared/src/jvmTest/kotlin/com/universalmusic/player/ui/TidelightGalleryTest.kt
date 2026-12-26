package com.universalmusic.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.universalmusic.player.app.SourceTools
import com.universalmusic.player.data.cache.*
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.library.*
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.data.playlist.PersistedPlaylistEntry
import com.universalmusic.player.data.settings.*
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.*
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.SleepTimerState
import com.universalmusic.player.domain.radio.*
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.ui.components.*
import com.universalmusic.player.ui.navigation.AppDestination
import com.universalmusic.player.ui.screens.*
import com.universalmusic.player.ui.theme.*
import java.awt.Color as Ink
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class TidelightGalleryTest {
    private val directory = File("build/tidelight-gallery")
    private val titles = listOf("Amber Sound", "Bloom Index", "Folding Light", "Mile Seventeen",
        "Glass Tunnels", "Hazel Wire", "Evening Signal", "The Blue Hour")
    private val artists = listOf("Nera Vale", "Iris Fleet", "Vela Minor", "Sera Fenn", "Arc Estate", "Eon North")
    private val album = "local:meridian"
    private val available = TrackAvailabilityInfo(TrackAvailability.AVAILABLE_LOCALLY, "Local", PlaybackSourceKind.LOCAL_FILE, "Local")
    private val settings = MutableStateFlow(AppSettings())
    private val ready = MutableStateFlow(ProviderState.AVAILABLE)
    private val actions = RecordedTrackActions(openCollection = {}, startStation = { _, _ -> true })
    private val covers by lazy { List(8) { i -> if (i == 3) null else cover(i) } }
    private val songs by lazy {
        titles.mapIndexed { i, title ->
            val song = track(title, artists[i % artists.size], provider = ProviderId.LOCAL, canonicalId = "local:$i")
            song.copy(artwork = covers[i], album = AlbumRef(album, "Low Meridian", covers.first(), 2026, song.artists.takeIf { i == 0 }.orEmpty()),
                sources = listOf(song.sources.first().copy(handle = PlaybackHandle.Url("/invented/$i.flac"))))
        }
    }

    @Test fun smallAndWideArtNeverFillTheHeader() {
        assertEquals(CoverFit.Panorama, coverFit(768, 768, 384f))
        assertEquals(CoverFit.Framed, coverFit(320, 180, 384f))
        assertEquals(CoverFit.Framed, coverFit(144, 144, 384f))
        assertEquals(CoverFit.Framed, coverFit(1280, 720, 384f))
        assertEquals(CoverFit.Landscape, coverFit(0, 0, 384f))
        // Spotify serves 640 px and YouTube Music 544 px. Both must fill a 384 dp phone at any density.
        assertEquals(CoverFit.Panorama, coverFit(640, 640, 384f))
        assertEquals(CoverFit.Panorama, coverFit(544, 544, 384f))
        assertEquals(CoverFit.Framed, coverFit(300, 300, 384f))
    }

    /** The mini player owns play. The cover opens the player and the Favorites card plays on tap. */
    @Test fun homeLeavesPlayToTheMiniPlayer() = runComposeUiTest {
        var focus by mutableStateOf<SessionFocus>(SessionFocus.Restored(songs.first(), isPlaying = false))
        val taps = mutableListOf<String>()
        setContent {
            KainosTheme(tidelightPalette(FolioTint.FOLIO, false), skinTokens(Skin.TIDELIGHT, phone = true)) {
                Column {
                    TideHomeHeader(focus, { taps += "open" }, { taps += "play" }, null)
                    TideFavorites(FavoritesSummary(8, 8, 0, 0, emptyList()), { taps += "favorites" }, { taps += "shuffle" }, Modifier, null)
                }
            }
        }
        for (label in listOf("Play", "Resume", "Play favorites")) onNodeWithContentDescription(label).assertDoesNotExist()
        onNodeWithText(songs.first().title).performClick()
        onNodeWithText("Favorites").performClick()
        onNodeWithContentDescription("Shuffle favorites").performClick()
        assertEquals(listOf("open", "favorites", "shuffle"), taps)
        // No mini player yet: the cover keeps its own button.
        focus = SessionFocus.LastPlayed(songs.first(), songs)
        waitForIdle()
        onNodeWithContentDescription("Play").performClick()
        assertEquals("play", taps.last())
    }

    @Test fun scrimAndAllTintVariantsMeetContrast() {
        for (under in listOf(Color.White, Color.Black, Color.Yellow, Color.Cyan, Color.Magenta)) {
            val shaded = TideScrim.compositeOver(under)
            assertTrue(contrastRatio(TideCream, shaded) >= 4.5)
            assertTrue(contrastRatio(Color(0xFFFFE3D3), shaded) >= 4.5)
        }
        for (dark in listOf(false, true)) for (tint in FolioTint.entries) {
            val scheme = resolveTheme(AppSettings(tint = tint, themeMode = ThemeMode.SYSTEM), dark, null, "Android").palette.scheme
            for (ground in listOf(scheme.background, scheme.surface, scheme.primaryContainer, scheme.surfaceVariant)) {
                for (text in listOf(scheme.onSurface, scheme.onSurfaceVariant, scheme.primary)) {
                    assertTrue(contrastRatio(text, ground) >= 4.5, "$tint dark=$dark $text on $ground")
                }
            }
            assertTrue(contrastRatio(scheme.onPrimary, scheme.primary) >= 4.5, "$tint dark=$dark button ink")
            // The owner asked for no pure white anywhere.
            for (colour in listOf(scheme.background, scheme.surface, scheme.surfaceContainerLowest, scheme.surfaceContainerLow,
                scheme.surfaceContainer, scheme.surfaceContainerHigh, scheme.surfaceBright, scheme.surfaceVariant, scheme.onPrimary)) {
                assertTrue(colour != Color.White, "$tint dark=$dark uses pure white")
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun dragFromMiniOpensRealControlsAndPredictiveBackReturnsToTheBar() =
        runDesktopComposeUiTest(width = 384, height = 853) {
            val open = mutableStateOf(false)
            lateinit var sheet: PlayerSheetState
            val song = track("Highwater", "Vela", provider = ProviderId.LOCAL)
            val state = MutableStateFlow(NowPlayingState(track = song, isPlaying = true))
            val queue = MutableStateFlow(PlaybackQueue(listOf(QueueItem("one", song)), shuffle = true))
            var openedQueue = false
            setContent {
                KainosTheme(AppSettings(), "Android") {
                    val scope = rememberCoroutineScope()
                    val presenter = remember { player(state, queue, scope) }
                    sheet = rememberPlayerSheet(384.dp, 853.dp, open)
                    AppScaffold(sheet, false, open.value, {}, false, player = {
                        TidePlayer(presenter.state.collectAsState().value, presenter, actions.presenter, rememberScrollState(),
                            true, { sheet.settle(false) }, { openedQueue = true }, {}, null, false)
                    }, queue = {}, actions = actions.presenter, bottomBar = {
                        PlayerBottomBar(sheet, true, AppDestination.Home, {}) {
                            MiniPlayerBar(song.title, song.artistLine, null, true, "Local", { sheet.settle(true) },
                                {}, {}, sheet = sheet, modifier = Modifier.testTag("mini"), onCoverBounds = { sheet.mini = it })
                        }
                    }) {}
                }
            }
            onNodeWithTag("mini").performTouchInput { swipe(center, center.copy(y = -550f), 400) }
            onNodeWithContentDescription("Turn shuffle off").assertIsDisplayed()
            onNodeWithContentDescription("Open queue").performClick()
            assertTrue(openedQueue)
            runOnIdle { sheet.preview().apply { update(.5f, 20L); cancel() } }
            onNodeWithContentDescription("Close now playing").assertIsDisplayed()
            runOnIdle { sheet.preview().apply { update(.9f, 40L); commit() } }
            onNodeWithTag("mini").assertIsDisplayed()
            onNodeWithContentDescription("Close now playing").assertDoesNotExist()
        }

    @Test fun renderPhone() {
        directory.mkdirs()
        for (dark in listOf(false, true)) for (name in listOf("home", "player", "library", "queue", "album")) {
            render(name, dark)
        }
        for (name in listOf("search", "search-empty", "settings", "appearance", "downloads", "rewind", "sitting", "artist",
            "home-idle", "home-first", "home-wide", "home-large", "player-wide", "player-small", "player-missing", "player-spotify",
            "player-large", "library-large", "queue-large", "album-missing", "player-error", "playlist", "player-sleep", "player-eq", "player-menu")) render(name)
    }

    private fun render(name: String, dark: Boolean = false) {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(scheduler)
        val large = name.endsWith("-large")
        val screen = name.substringBefore('-')
        val art = when (name.substringAfter('-')) {
            "missing" -> null
            "wide" -> cover(0, 320, 180)
            "small" -> cover(2, 128, 128)
            "spotify" -> cover(0, 640, 640)
            else -> covers.first()
        }
        val song = songs.first().copy(artwork = art,
            title = if (large) "Amber Sound at the End of the Longest Summer on the Meridian" else titles.first())
        val tracks = listOf(song) + songs.drop(1)
        val idle = name in listOf("home-idle", "home-first")
        val now = MutableStateFlow(if (idle) NowPlayingState() else NowPlayingState(
            track = song, positionMs = 106000, isPlaying = true, favorite = true, durationMs = 258000,
            error = if (name == "player-error") "The audio file could not be opened." else null,
            resolved = ResolvedPlayback(song, song.sources.first(), emptyList(), "Local")))
        val queue = MutableStateFlow(PlaybackQueue(tracks.mapIndexed { i, track -> QueueItem("q$i", track) },
            shuffle = screen == "player"))
        val station = MutableStateFlow<RadioSpec?>(RadioSpec("day", "Daybreak radio", listOf(songs[5].toPersisted(1)),
            reasons = tracks.associate { it.canonicalId to RadioReason(listOf(RadioPath(RadioLane.LIBRARY, "local:5")), "Daybreak") }))
        val start = 1_798_142_400_000L
        val sittings = List(8) { i ->
            val t = start - 34_000_000L * i
            ListeningSitting("s$i", t, t + 2000000, tracks, 1800000, artists.drop(i % artists.size).take(2))
        }
        val bindings = RadioBindings(station, { _, _ -> true }, {}, {
            MutableStateFlow(if (art == null) null else Waveform.of(List(64) { (it * 127 + it * it * 33) % 204 + 51 }))
        }, { sittings }, {})
        val palette = tidelightPalette(FolioTint.FOLIO, dark)
        // The covers' sizes only show their effect at the owner's real density (1440 px wide, 3.75x).
        val sharp = name in listOf("player-spotify", "player-wide", "player-small", "home-wide")
        val scale = if (sharp) 3.75f else 2f
        val scene = ImageComposeScene((384 * scale).toInt(), (853 * scale).toInt(), density = Density(scale, if (large) 1.3f else 1f), coroutineContext = dispatcher) {
            KainosTheme(palette, skinTokens(Skin.TIDELIGHT, phone = true)) {
                CompositionLocalProvider(LocalContentColor provides palette.scheme.onBackground, LocalRadioBindings provides bindings, LocalPlayingId provides song.canonicalId) {
                    val scope = rememberCoroutineScope()
                    val tab = when (screen) {
                        "search" -> AppDestination.Search
                        "library", "album", "artist", "playlist" -> AppDestination.Library
                        "settings", "appearance", "downloads" -> AppDestination.Settings
                        else -> AppDestination.Home
                    }
                    Column(Modifier.fillMaxSize().skinGround().padding(bottom = 22.dp)) {
                        val picture = screen in listOf("home", "album", "artist", "playlist", "player")
                        Spacer(Modifier.fillMaxWidth().height(30.dp).background(if (picture) TideStatus else Color.Transparent))
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                            when (screen) {
                                "player" -> {
                                    val presenter = remember { player(now, queue, scope) }
                                    val ui by presenter.state.collectAsState()
                                    TidePlayer(ui, presenter, actions.presenter, rememberScrollState(), true, {}, {}, {}, {}, true,
                                        below = {
                                            ProviderQualityRow("Local", "FLAC · 24-bit / 96 kHz", QualityClass.HiRes, null, true, false, {})
                                            ui.now.error?.let { NowPlayingErrorBlock(it, false, true, palette.scheme, {}, {}, {}) }
                                        })
                                    when (name) {
                                        "player-sleep" -> SleepTimerDialog(false, null, false, true, {}, {}, {}, {})
                                        "player-eq" -> EqualizerDialog("/invented/0.flac", song.title, true,
                                            { MutableStateFlow(null) }, { _, _ -> }, { _, _ -> scope.launch {} }, {}, {})
                                        "player-menu" -> Box(Modifier.align(androidx.compose.ui.Alignment.TopEnd)) {
                                            TrackActionsMenuButton(song, actions.presenter, true, {})
                                        }
                                    }
                                }
                                "queue" -> {
                                    val presenter = remember { QueuePresenter(queue, {}, {}, { false }, {}, { _, _ -> },
                                        { title, _ -> PersistedKainosPlaylist("new", title) }, scope,
                                        undoableEdit = MutableStateFlow(null), stopRadioAction = {},
                                        station = StationPresenter(station, queue, {}, scope)) }
                                    QueueContent(presenter, actions.presenter, false) {}
                                }
                                "home" -> {
                                    val presenter = remember { home(if (name == "home-first") emptyList() else tracks, now, scope) }
                                    val rewind = remember { RewindPresenter(ready, { if (idle) emptyList() else sittings }, scope) { start } }
                                    HomeContent(presenter, { _, _ -> }, {}, {}, {}, {}, trackActions = actions.presenter, rewind = rewind)
                                }
                                "library" -> {
                                    val presenter = remember { library(tracks + localTracks(520).drop(8), scope) }
                                    LibraryScreen(remember { MutableStateFlow("") }, { "" }, presenter, { _, _ -> },
                                        actions.presenter, playingTrackId = song.canonicalId)
                                }
                                "search" -> {
                                    val presenter = remember { SearchPresenter(settings, ready, ready, MutableStateFlow(emptyMap()),
                                        { UnifiedSearchResult(if (name == "search-empty") emptyList() else tracks.map {
                                            track(it.title, it.artistLine, provider = ProviderId.SPOTIFY, canonicalId = "spotify:${it.canonicalId}")
                                                .copy(artwork = it.artwork)
                                        }, emptyList(), emptyList(), emptyList(), emptyMap()) },
                                        { available }, scope, dispatcher).apply { setQuery("Amber") } }
                                    SearchScreen(presenter, { _, _ -> }, { _, _, _ -> }, actions.presenter, remember { emptyPages(scope) })
                                }
                                "settings", "appearance", "downloads" -> {
                                    val preferences = remember { SettingsPreferencesPresenter(settings, {}, scope) }
                                    val section = when (screen) {
                                        "appearance" -> SettingsSection.Appearance
                                        "downloads" -> SettingsSection.Downloads
                                        else -> SettingsSection.Playback
                                    }
                                    SettingsFrame(null, "Android", remember { mutableStateOf(section.name) }) { item, _ ->
                                        when (item) {
                                            SettingsSection.Downloads -> DownloadsContent(DownloadsSnapshot(emptyList(), 0, 2147483648L, 0, emptyList()),
                                                "Android", true, DownloadActions())
                                            SettingsSection.Appearance -> SettingsAppearanceSection(preferences, "Android")
                                            else -> SettingsPlaybackSection(preferences, "Android")
                                        }
                                    }
                                }
                                else -> {
                                    val pages = remember {
                                        val local = tracks.map { it.copy(album = song.album?.copy(artwork = art), artwork = art) }
                                        val entries = rewindEntries(sittings, localEpochDay(start))
                                        testCollectionStack(scope, testCollectionCatalog(Dispatchers.Unconfined,
                                            localTracks = MutableStateFlow(local),
                                            playlists = MutableStateFlow(listOf(PersistedKainosPlaylist("tidal", "On the Coast",
                                                entries = local.mapIndexed { i, track -> PersistedPlaylistEntry("entry$i", track.toPersisted(1)) }
                                            ))))).apply {
                                            push(when (screen) {
                                                "rewind" -> CollectionRef.Rewind(entries)
                                                "sitting" -> CollectionRef.Sitting(entries.first())
                                                "playlist" -> CollectionRef.KainosPlaylist("tidal", "On the Coast")
                                                "artist" -> CollectionRef.LibraryArtist(artists.first())
                                                else -> CollectionRef.LocalAlbum(album, "Low Meridian")
                                            })
                                        }
                                    }
                                    CollectionHost(pages, "Back", actions.presenter, { available }, emptyMap(), { _, _, _ -> }, {})
                                }
                            }
                        }
                        if (screen != "player" && screen != "queue") {
                            PlayerBottomBar(null, !idle, tab, {}) {
                                if (!idle) MiniPlayerBar(song.title, song.artistLine, art, true, "Local", {}, {}, {}, progress = { .41f })
                            }
                        }
                    }
                }
            }
        }
        try {
            // Coil file reads and the presenters' Default work complete outside virtual time.
            repeat(10) {
                scene.render(it * 180_000_000L).close()
                scheduler.advanceTimeBy(180)
                scheduler.runCurrent()
                Thread.sleep(22)
            }
            scene.render(2_000_000_000L).use { image ->
                val output = File(directory, name + (if (dark) "-dark" else "") + ".png")
                image.encodeToData()!!.use { output.writeBytes(it.bytes) }
                assertTrue(output.length() > 10000, name)
            }
        } finally {
            scene.close()
        }
    }

    private fun player(now: MutableStateFlow<NowPlayingState>, queue: MutableStateFlow<PlaybackQueue>, scope: CoroutineScope) =
        NowPlayingPresenter(now, queue, MutableStateFlow(.68f), settings, ready, MutableStateFlow(SleepTimerState()),
            MutableStateFlow(emptyMap()), false, { _, _ -> available }, {}, {}, {}, {}, {}, {}, { true }, { true },
            { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, scope)

    private fun library(tracks: List<Track>, scope: CoroutineScope) = LibraryPresenter(
        settings = settings, updateSettings = {}, savedTracks = MutableStateFlow(emptyList()),
        favorites = MutableStateFlow(setOf("local:0", "local:2")), localTracks = MutableStateFlow(tracks),
        localState = ready, spotifyTracks = MutableStateFlow(emptyList()), spotifyPlaylists = MutableStateFlow(emptyList()),
        kainosPlaylistRows = MutableStateFlow(emptyList()), homePins = MutableStateFlow(emptyList()),
        spotifyLibraryLoading = MutableStateFlow(false), spotifyLibraryError = MutableStateFlow(null),
        spotifyState = MutableStateFlow(ProviderState.UNAVAILABLE), downloads = MutableStateFlow(emptyMap()),
        onTrackAvailability = { available }, scope = scope,
    )

    private fun home(tracks: List<Track>, now: MutableStateFlow<NowPlayingState>, scope: CoroutineScope): HomePresenter {
        val local = MutableStateFlow(tracks)
        val pins = tracks.take(1).map { PersistedHomePin("pin", HomePinKind.ALBUM, album, "Low Meridian", artworkUrl = it.artwork?.url) }
        return HomePresenter(
            recentlyPlayed = local, homePins = MutableStateFlow(pins), favoriteIds = MutableStateFlow(tracks.map { it.canonicalId }.toSet()),
            savedTracks = MutableStateFlow(emptyList()), spotifyTracks = MutableStateFlow(emptyList()), spotifyState = ready,
            youtubeState = ready, localState = ready, localTracks = local, discoverWeekly = MutableStateFlow(null),
            kainosPlaylists = MutableStateFlow(emptyList()), spotifyPlaylists = MutableStateFlow(emptyList()), nowPlaying = now,
            settings = settings, ready = MutableStateFlow(true),
            sources = SourcesPresenter(settings = settings, tools = MutableStateFlow(SourceTools()), local = ready, tracks = local,
                spotify = ready, youtube = ready, desktop = false, folderPicker = true, defaultMusicFolder = { "" },
                recheckTools = {}, scope = scope).state,
            pickFolder = {}, defaultMusicFolder = { "" }, tracksInLocalFolder = { emptyList() },
            loadSpotifyPlaylistTracks = { emptyList() }, playKainosPlaylist = { false }, playAlbumById = { false },
            playLocalFolder = { false }, playFavoritesTracks = { false }, resumeListeningSession = {},
            moveHomePin = { _, _ -> }, unpinHome = {}, pinSuggestionHome = {}, scope = scope,
        )
    }

    /** Deterministic original test prints on disk exercise the same Coil path as embedded covers. */
    private fun cover(index: Int, width: Int = 896, height: Int = width): Artwork {
        val bitmap = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = bitmap.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.scale(width / 900.0, height / 900.0)
        val random = Random(index)
        if (index == 0) {
            g.paint = GradientPaint(0f, 0f, Ink(0x0F5665), 0f, 495f, Ink(0xFFBB86))
            g.fillRect(0, 0, 900, 900)
            g.paint = GradientPaint(0f, 190f, Ink(0xFFEB98), 0f, 452f, Ink(0xFF784E))
            g.fillOval(402, 191, 254, 254)
            for ((i, color) in listOf(0xC37962, 0x844D50, 0x374559, 0x19394A).withIndex()) {
                g.color = Ink(color)
                var drift = 0.0
                for (x in 0..900) {
                    drift = drift * .97 + random.nextDouble(-2.2, 2.2)
                    val y = 453 + 47 * i - abs(x - 497) * (0.44 + i * .1) + 22 * sin(x * .016 + i) + drift
                    g.drawLine(x, y.toInt(), x, 900)
                }
            }
            g.paint = GradientPaint(0f, 495f, Ink(0xFFBC77), 0f, 805f, Ink(0x00727C))
            g.fillRect(0, 495, 900, 420)
            repeat(3500) {
                val x = random.nextInt(900)
                val y = random.nextInt(496, 900)
                g.color = if (abs(x - 530) < random.nextInt(140)) Ink(255, 242, 154, 134) else Ink(0, 70, 89, 80)
                g.fillRect(x, y, random.nextInt(3, 25), 2)
            }
            g.color = Ink(0xFFECCC)
            g.fillPolygon(intArrayOf(439, 379, 439), intArrayOf(524, 623, 623), 3)
            g.fillPolygon(intArrayOf(449, 481, 449), intArrayOf(552, 623, 623), 3)
            g.color = Ink(0x082836)
            g.fillPolygon(intArrayOf(369, 491, 470, 393), intArrayOf(628, 628, 643, 643), 4)
            repeat(650) {
                val x = random.nextInt(900)
                val h = (abs(x - 450) * 1.5 - random.nextInt(220) + 27 * cos(x * .045)).toInt()
                g.fillPolygon(intArrayOf(x, x - 24, x + 24), intArrayOf(902 - h, 902, 902), 3)
            }
            if (width > height) {
                g.color = Ink.BLACK
                g.fillRect(0, 0, 900, 90)
                g.fillRect(0, 810, 900, 90)
            }
        } else {
            val color = listOf(0, 0xE84B1F, 0x251352, 0, 0xE3DFCF, 0xCAFF63, 0xAA3254, 0x1C4073)[index]
            g.color = Ink(color)
            g.fillRect(0, 0, 900, 900)
            g.translate(450, 450)
            repeat(100) {
                g.rotate(.13 + index * .06)
                g.color = if (index == 1) Ink(255, 196, 16, 230) else if (index == 2) Ink(173, 125, 255, 210) else Ink(12, 38, 40)
                if (index == 1) g.fillOval(105, -87, 324, 144)
                else g.drawOval(-400 + it * 2, -135, 780 - it * 3, 295 + it * 2)
            }
        }
        g.dispose()
        val file = File(directory, "art/$index-$width.png")
        file.parentFile.mkdirs()
        ImageIO.write(bitmap, "png", file)
        return Artwork(file.toURI().toString())
    }
}
