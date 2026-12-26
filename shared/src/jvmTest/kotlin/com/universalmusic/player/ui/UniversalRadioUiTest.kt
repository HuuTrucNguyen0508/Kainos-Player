package com.universalmusic.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.*
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.radio.*
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.ui.components.skinGround
import com.universalmusic.player.ui.screens.*
import com.universalmusic.player.ui.theme.*
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class UniversalRadioUiTest {
    private val songs = listOf(
        "Ghost" to "Hoshimachi Suisei", "Dramaturgy" to "Eve", "World.execute(me)" to "Mili",
        "Exit This Earth’s Atomosphere" to "Camellia", "Stellar Stellar" to "Hoshimachi Suisei",
        "A Turtle’s Heart" to "Mili", "Last Dance" to "Eve", "Palette" to "Tokoyami Towa",
    ).mapIndexed { i, (title, artist) ->
        val song = track(title, artist, provider = ProviderId.LOCAL, canonicalId = "file-$i")
        song.copy(sources = listOf(song.sources.first().copy(handle = PlaybackHandle.Url("/music/$i.flac"))))
    }
    private val playback = PlaybackQueue(songs.mapIndexed { i, track -> QueueItem("item-$i", track) })
    private val reason = RadioReason(listOf(RadioPath(RadioLane.LIBRARY, "file-4")), "Stellar Stellar")
    private val station = MutableStateFlow<RadioSpec?>(RadioSpec(
        "station", "Stellar Stellar radio", listOf(songs[4].toPersisted(1)),
        reasons = mapOf("file-0" to reason, "file-1" to reason.copy(paths = listOf(RadioPath(RadioLane.YOUTUBE, "seed"), RadioPath(RadioLane.SPOTIFY, "seed"))),
            "file-2" to reason.copy(paths = listOf(RadioPath(RadioLane.SOUND, "seed")))),
    ))
    private val waveform = Waveform.of(List(64) { (it * 127 + it * it * 33) % 204 + 51 })
    private val analysis = MutableStateFlow<Waveform?>(waveform)
    private val now = MutableStateFlow(NowPlayingState(
        track = songs.first(), positionMs = 92_000,
        resolved = ResolvedPlayback(songs.first(), songs.first().sources.first(), emptyList(), "Local"),
    ))
    private val entries = run {
        val start = LocalDateTime.of(2026, 12, 24, 22, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val rows = listOf(0, 7, 29, 48, 62, 70, 88, 124, 132, 141).mapIndexed { i, hours ->
            val t = start - hours * 3_600_000L
            val order = songs.drop(i % 5) + songs.take(1)
            ListeningSitting("s$i", t, t + 2_000_000, order, 220_000L * order.size, order.take(2).map { it.artistLine })
        }
        rewindEntries(rows, localEpochDay(start) + 1)
    }
    private val available = TrackAvailabilityInfo(TrackAvailability.AVAILABLE_LOCALLY, "Local", PlaybackSourceKind.LOCAL_FILE, "Local")
    private var loaded = emptyList<Track>()
    private var seeded = emptyList<Track>()
    private val calls = mutableListOf<String>()
    private val bindings = RadioBindings(
        station, { tracks, _ -> seeded = tracks; true },
        { station.value = station.value!!.copy(dials = it) },
        { calls += it; analysis }, { entries.map { it.sitting } }, { loaded = it },
    )
    private val actions = RecordedTrackActions(startStation = bindings.startStation)

    @Composable
    private fun Queue(dense: Boolean = false, long: Boolean = false) {
        val scope = rememberCoroutineScope()
        val presenter = remember {
            val tracks = songs + if (long) localTracks(150) else emptyList()
            val queue = MutableStateFlow(PlaybackQueue(tracks.mapIndexed { i, track -> QueueItem("item-$i", track) }))
            QueuePresenter(queue, {}, {}, { false }, {}, { _, _ -> }, { name, _ -> PersistedKainosPlaylist("p", name) },
                scope, undoableEdit = MutableStateFlow(null), stopRadioAction = { station.value = null },
                station = StationPresenter(station, queue, bindings.setStationDials, scope))
        }
        QueueContent(presenter, actions.presenter, dense) {}
    }

    @Composable
    private fun History(initial: CollectionRef? = null) {
        val scope = rememberCoroutineScope()
        val stack = remember {
            val album = AlbumRef("local:album", "Stellar collection")
            val local = MutableStateFlow(songs.map { it.copy(album = album) })
            val catalog = testCollectionCatalog(Dispatchers.Unconfined, localTracks = local)
            testCollectionStack(scope, catalog).apply { initial?.let(::push) }
        }
        PagesOverTab(stack, rememberSaveableStateHolder(), "Home", "Back to Home", actions.presenter,
            { available }, emptyMap(), { _, _, _ -> error("Unexpected play") }, {}) {
            RewindEntryPoint(entries) { stack.push(CollectionRef.Rewind(entries)) }
        }
    }

    @Test fun stationIsWithinReachOnALongQueueAndDialsWorkAtLargeType() =
        runDesktopComposeUiTest(width = 320, height = 800) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) { TestTheme { Queue(long = true) } }
            }
            onNodeWithText("Like Stellar Stellar, from your library", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Mixed").assertIsSelected()
            onNodeWithText("Far").assertIsDisplayed().performClick()
            onNodeWithText("New to me").assertIsDisplayed().performClick()
            onNodeWithText("Finding songs…").assertIsDisplayed()
            onNodeWithText("Far").assertIsSelected()
            onNodeWithText("New to me").assertIsSelected()
            assertEquals(RadioDials(RadioFamiliarity.NEW, RadioDistance.FAR), station.value?.dials)
            onNodeWithText("Stop radio").performClick()
            onNodeWithText("Familiarity").assertDoesNotExist()
        }

    @Test fun emptyRewindUsesNoSpaceAndNoEntry() = runDesktopComposeUiTest(width = 320, height = 300) {
        setContent { TestTheme { RewindEntryPoint(emptyList()) { error("No history") } } }
        onNodeWithText("Rewind").assertDoesNotExist()
    }

    @Test fun collectionAndLocalMenuBothStartStations() = runDesktopComposeUiTest(width = 412, height = 915) {
        setContent { TestTheme { History(CollectionRef.LocalAlbum("local:album", "Stellar collection")) } }
        onNodeWithText("Start radio").performClick()
        assertEquals(RadioSpec.MAX_SEEDS, seeded.size)
        onNodeWithContentDescription("More actions for Ghost").performClick()
        onAllNodesWithText("Start radio").onLast().performClick()
        assertEquals(listOf("file-0"), seeded.map { it.canonicalId })
    }

    @Test fun rewindUsesTheHomeStackAndPreservesOrderForAllActions() =
        runDesktopComposeUiTest(width = 360, height = 840) {
            setContent { TestTheme { CompositionLocalProvider(LocalRadioBindings provides bindings) { History() } } }
            onNodeWithText("Rewind").performClick()
            onNodeWithText("Yesterday").assertIsDisplayed()
            onNode(hasText("22:10") and hasText(entries.first().artists)).performClick()
            onNodeWithText("Last night, 22:10").assertIsDisplayed()
            onNodeWithText("Load paused").performClick()
            assertEquals(entries.first().sitting.tracks, loaded)
            onNodeWithText("Start radio").performClick()
            assertEquals(stationSeeds(loaded), seeded)
            onNodeWithText("Save as playlist").performClick()
            onNodeWithText("Save").performClick()
            waitForIdle()
            assertTrue(actions.calls.single().endsWith(loaded.joinToString { it.canonicalId }))
            onNodeWithContentDescription("Back to Rewind").performClick()
            onNodeWithContentDescription("Back to Home").performClick()
            onNodeWithText(entries.first().summary, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test fun lateAnalysisKeepsSliderHeightGestureHapticsAndSemantics() = runDesktopComposeUiTest(width = 412, height = 260) {
        analysis.value = null
        val seeks = mutableListOf<Long>()
        val events = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { events += hapticFeedbackType }
        }
        setContent {
            TestTheme {
                CompositionLocalProvider(LocalRadioBindings provides bindings, LocalHapticFeedback provides feedback) {
                    Column {
                        NowPlayingTitle(now.value.track, null, null, playback)
                        NowPlayingProgress(now) { seeks += it }
                    }
                }
            }
        }
        onNodeWithText(reason.line()).assertIsDisplayed()
        val slider = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        val bounds = slider.getBoundsInRoot()
        val plain = slider.captureToImage().toPixelMap()
        slider.performTouchInput { down(center); moveTo(centerLeft); moveTo(center) }
        runOnIdle { analysis.value = waveform }
        waitForIdle()
        assertTrue(seeks.isEmpty())
        slider.performTouchInput { up() }
        waitForIdle()
        assertEquals(1, seeks.size)
        assertEquals(listOf(HapticFeedbackType.Confirm), events)
        assertEquals(bounds, slider.getBoundsInRoot())
        val peaks = slider.captureToImage().toPixelMap()
        assertTrue((0 until plain.width).any { plain[it, plain.height / 2] != peaks[it, peaks.height / 2] })
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(.75f) }
        assertEquals(180_000L, seeks.last())
        runOnIdle { now.value = now.value.copy(positionMs = 150_000) }
        waitForIdle()
        assertEquals(listOf("/music/0.flac"), calls)
        runOnIdle { station.value = null }
        onNodeWithText(reason.line()).assertDoesNotExist()
    }

    @Composable
    private fun Player() {
        val track = songs.first()
        val scheme = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            NowPlayingArtwork(track.title, track.artwork, 360.dp, true, false, scheme.primary) {}
            Spacer(Modifier.height(24.dp))
            NowPlayingTitle(track, track.canonicalId, actions.presenter, playback)
            Spacer(Modifier.height(12.dp))
            NowPlayingProgress(now) {}
            Spacer(Modifier.height(8.dp))
            NowPlayingTransport(track, true, false, false, PlaybackQueue(),
                repeatDisplay(RepeatMode.OFF), shuffleDisplay(false), false, null, scheme,
                {}, {}, {}, { true }, {}, {}, {}, {}, {}, equalizerAvailable = true)
            NowPlayingVolume(remember { MutableStateFlow(.78f) }, scheme, {}, {})
            ProviderQualityRow(ProviderId.LOCAL.displayName, "16-bit · 44.1 kHz", QualityClass.Cd, null, false, false, {})
        }
    }

    @Test fun renderStationAndHistory() {
        render("queue", Skin.FOLIO) { Queue() }
        render("home", Skin.FOLIO) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                FavoritesHero(FavoritesSummary(8, 8, 0, 0, emptyList()), true, {}, {})
                Spacer(Modifier.height(20.dp))
                RewindEntryPoint(entries) {}
                ContinueListeningSection(songs, 1, { _, _ -> }, trackActions = actions.presenter)
            }
        }
        render("album", Skin.FROST) { History(CollectionRef.LocalAlbum("local:album", "Stellar collection")) }
        render("player", Skin.CAELESTIA) { Player() }
        render("rewind", Skin.FROST) { History(CollectionRef.Rewind(entries)) }
        render("sitting", Skin.FOLIO) { History(CollectionRef.Sitting(entries.first())) }
        render("desktop", Skin.NYX, phone = false) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { History(CollectionRef.Sitting(entries.first())) }
                Box(Modifier.width(388.dp)) { Player() }
                Box(Modifier.width(400.dp)) { Queue(dense = true) }
            }
        }
        render("desktop-history", Skin.STILLWATER, phone = false) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { History(CollectionRef.Rewind(entries)) }
                Box(Modifier.width(388.dp)) { Player() }
                Box(Modifier.width(400.dp)) { Queue(dense = true) }
            }
        }
    }

    private fun render(name: String, skin: Skin, phone: Boolean = true, content: @Composable () -> Unit) {
        val scheduler = TestCoroutineScheduler()
        val palette = when (skin) {
            Skin.NYX -> nyxPalette()
            Skin.FROST -> frostPalette(true)
            Skin.STILLWATER -> Stillwater.palette
            else -> folioPalette(FolioTint.FOLIO, skin == Skin.CAELESTIA)
        }
        val scene = ImageComposeScene(
            width = if (phone) 824 else 1440, height = if (phone) 1830 else 900,
            density = Density(if (phone) 2f else 1f), coroutineContext = StandardTestDispatcher(scheduler),
        ) {
            KainosTheme(palette, skinTokens(skin, phone = phone)) {
                CompositionLocalProvider(LocalContentColor provides palette.scheme.onBackground, LocalRadioBindings provides bindings) {
                    SkinGroundHost { Box(Modifier.fillMaxSize().skinGround()) { content() } }
                }
            }
        }
        try {
            repeat(6) { scene.render(it * 250_000_000L).close(); scheduler.runCurrent() }
            if (skin == Skin.STILLWATER) {
                // Stillwater decodes the bundled sky on Dispatchers.IO. Virtual frames alone
                // can finish before that worker, capturing a flat fallback on a warm JVM.
                val deadline = System.nanoTime() + 5_000_000_000L
                while (true) {
                    scheduler.runCurrent()
                    val ready = scene.render(2_000_000_000L).use { frame ->
                        org.jetbrains.skia.Bitmap.makeFromImage(frame).use { pixels ->
                            // The top margin of the Rewind pane contains only sky.
                            (1..10).map { pixels.getColor(it * 50, 2) }.distinct().size > 1
                        }
                    }
                    if (ready) break
                    check(System.nanoTime() < deadline) { "Stillwater wallpaper did not load" }
                    Thread.sleep(25)
                }
            }
            val directory = File("build/radio-gallery").apply { mkdirs() }
            scene.render(2_000_000_000L).use { image ->
                File(directory, "$name.png").writeBytes(checkNotNull(image.encodeToData()).bytes)
            }
        } finally {
            scene.close()
        }
    }
}
