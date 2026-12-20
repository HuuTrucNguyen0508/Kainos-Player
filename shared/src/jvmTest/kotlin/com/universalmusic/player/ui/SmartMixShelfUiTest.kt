package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.universalmusic.player.app.SourceTools
import com.universalmusic.player.data.library.PersistedHomePin
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.mix.MixBond
import com.universalmusic.player.domain.mix.MixIdentity
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.ui.components.FrostGround
import com.universalmusic.player.ui.components.NyxGround
import com.universalmusic.player.ui.components.skinGround
import com.universalmusic.player.ui.screens.HomeContent
import com.universalmusic.player.ui.screens.HomePresenter
import com.universalmusic.player.ui.screens.SourcesPresenter
import com.universalmusic.player.ui.theme.KainosPalette
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.folioPalette
import com.universalmusic.player.ui.theme.frostPalette
import com.universalmusic.player.ui.theme.nyxPalette
import com.universalmusic.player.ui.theme.skinTokens
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Songs from all three sources, never one artist twice in a row. */
private fun mixSongs(lead: String, others: List<String>, count: Int): List<Track> {
    val artists = listOf(lead) + others
    val providers = listOf(ProviderId.LOCAL, ProviderId.SPOTIFY, ProviderId.YOUTUBE_MUSIC, ProviderId.SPOTIFY)
    return List(count) { i ->
        val artist = artists[i % artists.size]
        track("$artist song $i", artist, provider = providers[i % providers.size], canonicalId = "mix:$lead:$i")
    }
}

private val today = localEpochDay(currentTimeMillis())

private val circle = SmartMix(
    id = "circle:ada",
    identity = MixIdentity.Circle(listOf("Ada", "Bram", "Cleo", "Dex", "Eli"), MixBond.PLAYED_TOGETHER),
    tracks = mixSongs("Ada", listOf("Bram", "Cleo", "Dex", "Eli"), 28),
    freshCount = 11,
    day = today,
)

private val genre = SmartMix(
    id = "genre:ambient",
    identity = MixIdentity.Genre("ambient", listOf("Mara", "Noor", "Otto")),
    tracks = mixSongs("Mara", listOf("Noor", "Otto"), 18),
    freshCount = 0,
    day = today,
)

private val liked = SmartMix(
    id = "circle:gil",
    identity = MixIdentity.Circle(listOf("Gil", "Hana", "Ivo"), MixBond.LIKED_TOGETHER),
    tracks = mixSongs("Gil", listOf("Hana", "Ivo"), 30),
    freshCount = 14,
    day = today,
)

/** Home with [mixes]; [listened] false is a listener with only Spotify Liked Songs: no files, hearts or plays. */
private class MixHome(mixes: List<SmartMix>, private val listened: Boolean = true, private val clock: () -> Long = ::currentTimeMillis) {
    val mixes = MutableStateFlow(mixes)
    var played: Pair<List<Track>, Int>? = null
    val saved = mutableListOf<Pair<String, List<Track>>>()
    /** Lives in AppContainer, so it outlasts each Home presenter. */
    val savedMixes = MutableStateFlow(emptyMap<String, Long>())

    fun presenter(scope: CoroutineScope) = HomePresenter(
        recentlyPlayed = MutableStateFlow(if (listened) localTracks(4) else emptyList()),
        homePins = MutableStateFlow(emptyList<PersistedHomePin>()),
        favoriteIds = MutableStateFlow(if (listened) setOf("local:1") else emptySet()),
        savedTracks = MutableStateFlow(emptyList()),
        spotifyTracks = MutableStateFlow(emptyList()),
        spotifyState = MutableStateFlow(ProviderState.AVAILABLE),
        youtubeState = MutableStateFlow(ProviderState.AVAILABLE),
        localState = MutableStateFlow(ProviderState.AVAILABLE),
        localTracks = MutableStateFlow(if (listened) localTracks(12) else emptyList()),
        discoverWeekly = MutableStateFlow<Playlist?>(null),
        kainosPlaylists = MutableStateFlow(emptyList()),
        spotifyPlaylists = MutableStateFlow(emptyList()),
        nowPlaying = MutableStateFlow(NowPlayingState()),
        settings = MutableStateFlow(AppSettings()),
        ready = MutableStateFlow(true),
        sources = SourcesPresenter(
            settings = MutableStateFlow(AppSettings()),
            tools = MutableStateFlow(SourceTools()),
            local = MutableStateFlow(ProviderState.AVAILABLE),
            tracks = MutableStateFlow(localTracks(12)),
            spotify = MutableStateFlow(ProviderState.AVAILABLE),
            youtube = MutableStateFlow(ProviderState.AVAILABLE),
            desktop = true,
            folderPicker = true,
            defaultMusicFolder = { "" },
            recheckTools = {},
            scope = scope,
        ).state,
        pickFolder = {},
        defaultMusicFolder = { "" },
        tracksInLocalFolder = { emptyList() },
        loadSpotifyPlaylistTracks = { emptyList() },
        playKainosPlaylist = { false },
        playAlbumById = { false },
        playLocalFolder = { false },
        playFavoritesTracks = { false },
        resumeListeningSession = {},
        moveHomePin = { _, _ -> },
        unpinHome = {},
        pinSuggestionHome = {},
        scope = scope,
        clock = clock,
        smartMixes = mixes,
        createPlaylist = { title, tracks -> saved += title to tracks },
        savedMixes = savedMixes,
    )

    @Composable
    fun Content() {
        val scope = rememberCoroutineScope()
        val presenter = remember { presenter(scope) }
        HomeContent(
            presenter = presenter,
            onPlayTracks = { tracks, index -> played = tracks to index },
            onOpenNowPlaying = {},
            onOpenSettings = {},
            onOpenSearch = {},
            onOpenLibrary = {},
        )
    }
}

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class, ExperimentalComposeUiApi::class)
class SmartMixShelfUiTest {
    private fun ComposeUiTest.show(home: MixHome) = setContent { TestTheme { home.Content() } }

    @Test fun phoneHomeLoadsOffscreenMixesOnlyWhenScrolledIntoView() =
        runDesktopComposeUiTest(width = 384, height = 580) {
            val home = MixHome(listOf(circle, genre))
            show(home)
            onNodeWithText("Smart mixes", useUnmergedTree = true).assertDoesNotExist()
            onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Smart mixes"))
            onNodeWithText("Smart mixes", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithContentDescription("Play Ada mix.", substring = true).performScrollTo().performClick()
            assertEquals(circle.tracks to 0, home.played)
        }

    @Test fun homeKeepsTheVisibleShelfWhenCardsSwitchBetweenStackAndRow() =
        runDesktopComposeUiTest(width = 1192, height = 360) {
            val home = MixHome(listOf(circle, genre))
            var width by mutableStateOf(812.dp)
            setContent { TestTheme { Box(Modifier.width(width)) { home.Content() } } }
            onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Smart mixes"))
            val shelf = onNodeWithText("Smart mixes", useUnmergedTree = true)
            shelf.assertIsDisplayed()
            runOnIdle { width = 1192.dp }
            shelf.assertIsDisplayed()
            runOnIdle { width = 812.dp }
            shelf.assertIsDisplayed()
        }

    @Test fun phoneHomeKeepsTheVisibleShelfAfterVisitingAnotherTab() =
        runDesktopComposeUiTest(width = 384, height = 580) {
            val home = MixHome(listOf(circle, genre))
            var onHome by mutableStateOf(true)
            setContent {
                TestTheme {
                    val tabs = rememberSaveableStateHolder()
                    if (onHome) tabs.SaveableStateProvider("Home") { home.Content() } else Text("Library")
                }
            }
            onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Smart mixes"))
            val shelf = onNodeWithText("Smart mixes", useUnmergedTree = true)
            shelf.assertIsDisplayed()
            val before = shelf.getBoundsInRoot().top

            onHome = false
            waitForIdle()
            onNodeWithText("Library").assertIsDisplayed()
            onHome = true
            waitForIdle()

            shelf.assertIsDisplayed()
            assertEquals(before, shelf.getBoundsInRoot().top, "Home comes back where it was left")
        }

    @Test fun tappingAMixPlaysItsSongsFromTheTop() = runComposeUiTest {
        val home = MixHome(listOf(circle, genre))
        show(home)

        onNodeWithContentDescription("Play Ada mix. Artists you play together. With Bram, Cleo, Dex and more. 28 songs · 11 rarely played", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertEquals(circle.tracks to 0, home.played)
    }

    @Test fun eachCardSaysWhyItsSongsGoTogether() = runComposeUiTest {
        show(MixHome(listOf(circle, genre, liked)))

        onNodeWithContentDescription("Play Ambient mix. Tagged ambient in your files. Mara, Noor and Otto. 18 songs, ", substring = true).assertExists()
        onNodeWithContentDescription("Play Gil mix. Liked around the same time. With Hana and Ivo.", substring = true).assertExists()
        // The card names its source blend for screen readers as the hairline shows it.
        onNodeWithContentDescription("7 Local, 14 Spotify, 7 YouTube.", substring = true).assertExists()
        onAllNodesWithContentDescription("Save ", substring = true).fetchSemanticsNodes().also { assertEquals(3, it.size) }.forEach { button ->
            val minimum = 48 * density.density
            assertTrue(button.size.width >= minimum && button.size.height >= minimum, "save target ${button.size}")
        }
    }

    @Test fun aScreenReaderHearsEachCardOnceWithoutItsCoverLetters() = runComposeUiTest {
        show(MixHome(listOf(circle)))

        // No song has art, so the cover is lettered placeholders; the letters are decoration.
        val card = onNodeWithContentDescription("Play Ada mix.", substring = true).fetchSemanticsNode().config
        assertEquals(1, card[SemanticsProperties.ContentDescription].size, card.toString())
        assertEquals(null, card.getOrNull(SemanticsProperties.Text), card.toString())
    }

    @Test fun savingAMixMakesAKainosPlaylistAndSaysSo() = runComposeUiTest {
        val home = MixHome(listOf(circle))
        show(home)

        onNodeWithContentDescription("Save Ada mix as a playlist").performScrollTo().performClick()
        waitForIdle()

        assertEquals(listOf("Ada mix" to circle.tracks), home.saved)
        assertEquals(null, home.played)
        onNodeWithText("Saved \"Ada mix\" to your playlists.", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun aSavedMixStaysSavedAfterLeavingHomeAndComingBack() = runComposeUiTest {
        val home = MixHome(listOf(circle, genre))
        var onHome by mutableStateOf(true)
        setContent { TestTheme { if (onHome) home.Content() } }

        onNodeWithContentDescription("Save Ada mix as a playlist").performScrollTo().performClick()
        waitForIdle()
        onNodeWithContentDescription("Saved Ada mix as a playlist").assertIsNotEnabled()

        onHome = false
        waitForIdle()
        onHome = true
        waitForIdle()

        onNodeWithContentDescription("Saved Ada mix as a playlist").performScrollTo().assertIsNotEnabled()
        onNodeWithContentDescription("Save Ambient mix as a playlist").assertIsEnabled()
        assertEquals(listOf("Ada mix"), home.saved.map { it.first })
    }

    @Test fun aMixSavedJustAfterMidnightCountsOnlyForTheDayItWasBuiltFor() = runComposeUiTest {
        // At 00:02 the shelf still shows yesterday's Ada mix: the feed checks the day every few minutes.
        val home = MixHome(listOf(circle.copy(day = today - 1)))
        show(home)
        onNodeWithContentDescription("Save Ada mix as a playlist").performScrollTo().performClick()
        waitForIdle()
        onNodeWithContentDescription("Saved Ada mix as a playlist").assertIsNotEnabled()

        // Today's Ada mix keeps the id but has new songs, and has not been saved.
        home.mixes.value = listOf(circle.copy(day = today, tracks = circle.tracks.reversed()))
        waitForIdle()

        onNodeWithContentDescription("Save Ada mix as a playlist").performScrollTo().assertIsEnabled()
    }

    @Test fun theShelfIsHiddenWithoutMixesAndAppearsWhenTheyArrive() = runComposeUiTest {
        val home = MixHome(emptyList())
        show(home)
        onNodeWithText("Smart mixes", useUnmergedTree = true).assertDoesNotExist()

        home.mixes.value = listOf(genre)
        waitForIdle()

        onNodeWithText("Smart mixes", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun aListenerWithOnlyLikedSongsSeesTheirMixesInsteadOfFirstRun() = runComposeUiTest {
        show(MixHome(listOf(liked), listened = false))

        onNodeWithText("Smart mixes", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithContentDescription("Play Gil mix.", substring = true).assertExists()
    }

    /**
     * Renders the whole Home with three mixes in every skin, light and dark, at two phone widths,
     * desktop and spread, checks every card and save button sits inside the page without overlapping,
     * and writes each frame as a PNG under `build/smart-mix-proof` for review.
     */
    @Test fun theShelfFitsEverySkinAtPhoneAndDesktopWidths() {
        val output = File(System.getProperty("user.dir"), "build/smart-mix-proof").apply { mkdirs() }
        for (skin in Skin.entries) for (dark in listOf(false, true)) for (width in listOf(360, 400, 1600, 2200)) {
            if (skin == Skin.NYX && !dark) continue
            val name = "${skin.name.lowercase()}-${if (dark) "dark" else "light"}-$width"
            render(File(output, "$name.png"), width, 1500, skin, dark, content = { savedAmbient().Content() }) { nodes ->
                fun described(match: (String) -> Boolean) = nodes.filter { node ->
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()?.let(match) == true
                }
                // At density 1 a pixel is a dp; the position and size are the laid-out box, not the scroll viewport's clip.
                fun SemanticsNode.box() = Rect(positionInRoot, size.toSize())
                val cards = described { it.startsWith("Play ") && it.contains(" mix.") }.map { it.box() }
                // The icon carries the words; the box around it is the 48 dp touch target.
                val saves = described { (it.startsWith("Save ") || it.startsWith("Saved ")) && it.endsWith(" as a playlist") }
                    .map { icon -> generateSequence(icon) { it.parent }.first { it.size.width >= 48 && it.size.height >= 48 }.box() }
                assertEquals(3, cards.size, "$name cards")
                assertEquals(3, saves.size, "$name save buttons")
                (cards + saves).forEach { box -> assertTrue(box.left >= 0f && box.right <= width, "$name: $box outside 0..$width") }
                cards.forEachIndexed { i, a -> cards.drop(i + 1).forEach { b -> assertFalse(a.overlaps(b), "$name: cards $a and $b overlap") } }
                saves.forEach { save -> assertTrue(cards.any { it.contains(save.topLeft) && it.contains(save.bottomRight - Offset(1f, 1f)) }, "$name: save $save outside every card") }
            }
        }
    }

    /** Three mixes with the Ambient mix already saved today, so the proof shows both save states. */
    private fun savedAmbient() = MixHome(listOf(circle, genre, liked)).apply {
        savedMixes.value = mapOf(genre.id to genre.day)
    }

    private fun palette(skin: Skin, dark: Boolean): KainosPalette = when (skin) {
        Skin.FROST -> frostPalette(dark)
        Skin.NYX -> nyxPalette()
        else -> folioPalette(FolioTint.FOLIO, dark)
    }

    /** Renders [content] to [png], then runs [check] on every semantics node while the layout is still live. */
    private fun render(png: File, width: Int, height: Int, skin: Skin, dark: Boolean, content: @Composable () -> Unit, check: (List<SemanticsNode>) -> Unit) {
        val scheduler = TestCoroutineScheduler()
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f), coroutineContext = StandardTestDispatcher(scheduler)) {
            val palette = palette(skin, dark)
            KainosTheme(palette, skinTokens(skin)) {
                // The app's scaffold sets this; without it text falls back to black.
                CompositionLocalProvider(LocalContentColor provides palette.scheme.onBackground) {
                    when (skin) {
                        Skin.FROST -> FrostGround(Modifier.fillMaxSize()) { content() }
                        Skin.NYX -> NyxGround(Modifier.fillMaxSize()) { content() }
                        else -> Box(Modifier.fillMaxSize().skinGround()) { content() }
                    }
                }
            }
        }
        try {
            repeat(4) {
                scene.render(it * 500_000_000L).close()
                scheduler.runCurrent()
            }
            scene.render(2_000_000_000L).use { image -> png.writeBytes(checkNotNull(image.encodeToData()).bytes) }
            fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
            check(scene.semanticsOwners.flatMap { descendants(it.unmergedRootSemanticsNode) })
        } finally {
            scene.close()
        }
    }
}
