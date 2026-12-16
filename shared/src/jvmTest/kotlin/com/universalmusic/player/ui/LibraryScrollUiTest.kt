package com.universalmusic.player.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.TrackSort
import com.universalmusic.player.ui.screens.LibraryLedgerBar
import com.universalmusic.player.ui.screens.LibraryPresenter
import com.universalmusic.player.ui.screens.LibraryScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalTestApi::class)
class LibraryScrollUiTest {
    @Test fun offlineCountsFitAboveTheControlsOnPhones() = runDesktopComposeUiTest(width = 384, height = 400) {
        setContent {
            LibraryLedgerBar(
                countLine = "536 ready offline", localCount = 525, cachedCount = 11, spotifyCount = 0,
                localOnly = true, favoritesOnly = false, localScanning = false, spotifyConnected = false,
                spotifyLoading = false, onRefreshSpotify = {}, sortLabel = "Recent", sortMenuOpen = false,
                onSortMenuOpen = {}, onSortMenuDismiss = {}, onSortSelected = {}, currentSort = TrackSort.RECENTLY_ADDED,
                playLabel = "Play offline", onPlay = {}, showActions = true, onShuffle = {},
            )
        }
        for (label in listOf("536 ready offline", "525 local", "11 cached", "Recent", "Play offline")) {
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val text = layouts.single()
            assertEquals(1, text.lineCount, label)
            assertEquals(label.length, text.getLineEnd(0, visibleEnd = true), label)
            assertTrue(!text.isLineEllipsized(0), label)
            assertTrue(text.getLineRight(0) <= text.size.width + 1f, label)
        }
    }

    private fun presenter(tracks: List<Track>, favorites: Set<String>, scope: CoroutineScope): LibraryPresenter {
        val settings = MutableStateFlow(AppSettings())
        return LibraryPresenter(
            settings = settings,
            updateSettings = { settings.value = it(settings.value) },
            savedTracks = MutableStateFlow(emptyList()),
            favorites = MutableStateFlow(favorites),
            localTracks = MutableStateFlow(tracks),
            localState = MutableStateFlow(ProviderState.AVAILABLE),
            spotifyTracks = MutableStateFlow(emptyList()),
            spotifyPlaylists = MutableStateFlow(emptyList()),
            kainosPlaylistRows = MutableStateFlow(emptyList()),
            homePins = MutableStateFlow(emptyList()),
            spotifyLibraryLoading = MutableStateFlow(false),
            spotifyLibraryError = MutableStateFlow(null),
            spotifyState = MutableStateFlow(ProviderState.UNAVAILABLE),
            downloads = MutableStateFlow(emptyMap()),
            onTrackAvailability = { TrackAvailabilityInfo(TrackAvailability.AVAILABLE_LOCALLY, "Local", PlaybackSourceKind.LOCAL_FILE, "Local") },
            scope = scope,
        )
    }

    private fun ComposeUiTest.showLibrary(tracks: List<Track>, favorites: Set<String> = emptySet()) {
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val presenter = remember { presenter(tracks, favorites, scope) }
                LibraryScreen(MutableStateFlow(""), { "" }, presenter, { _, _ -> }, RecordedTrackActions().presenter)
            }
        }
    }

    private fun ComposeUiTest.songList() = onNode(hasScrollToIndexAction())

    @Test fun togglingAFilterGoesToTheTopAndStaysThere() = runDesktopComposeUiTest(width = 800, height = 700) {
        showLibrary(localTracks(120))
        songList().performScrollToIndex(90)
        waitForIdle()
        onNodeWithText("Song 000", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithText("Local files only", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Song 000", useUnmergedTree = true).assertIsDisplayed()

        // The old clamp fired again on later frames: the list must not snap back on the next one.
        songList().performScrollToIndex(5)
        waitForIdle()
        onNodeWithText("Song 000", useUnmergedTree = true).assertDoesNotExist()
    }

    /** A slow real drag, because the regression lived in the nested scroll that semantics scrolling skips. */
    private fun ComposeUiTest.drag(pixels: Float) {
        songList().performTouchInput {
            swipe(center, center.copy(y = center.y + pixels), durationMillis = 800)
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.topOf(title: String) =
        onNodeWithText(title, useUnmergedTree = true).getBoundsInRoot().top.value

    @Test fun aShortFavoritesListScrollsBothWays() = runDesktopComposeUiTest(width = 800, height = 480) {
        val library = localTracks(40)
        showLibrary(library, favorites = library.take(20).map { it.canonicalId }.toSet())
        onNodeWithText("Favorites only", useUnmergedTree = true).performClick()
        waitForIdle()

        // Down: the header collapses, then the rows move.
        val rowBefore = topOf("Song 001")
        drag(-120f)
        assertTrue(topOf("Song 001") < rowBefore, "Dragging moves the list")
        repeat(3) { drag(-120f) }
        onNodeWithText("Search library", useUnmergedTree = true).assertIsNotDisplayed()

        // Back a little: the rows move. The chrome must not steal this motion to reopen itself.
        val tabsWhileCollapsed = topOf("Songs")
        drag(150f)
        assertEquals(tabsWhileCollapsed, topOf("Songs"), "The chrome stays closed while the rows have room to move")

        // All the way up: the first row returns, and nothing yanks the list on a later frame.
        repeat(5) { drag(120f) }
        onNodeWithText("Song 000", useUnmergedTree = true).assertIsDisplayed()
        val back = topOf("Song 000")
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(back, topOf("Song 000"), "The list stays where it was left")
    }

    @Test fun comingBackKeepsTheScrollPosition() = runDesktopComposeUiTest(width = 800, height = 700) {
        var inLibrary by mutableStateOf(true)
        val library = localTracks(120)
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val presenter = remember { presenter(library, emptySet(), scope) }
                val tabs = rememberSaveableStateHolder()
                if (inLibrary) {
                    tabs.SaveableStateProvider("Library") {
                        LibraryScreen(MutableStateFlow(""), { "" }, presenter, { _, _ -> }, RecordedTrackActions().presenter)
                    }
                } else {
                    Text("Now Playing")
                }
            }
        }
        songList().performScrollToIndex(80)
        waitForIdle()
        onNodeWithText("Song 079", useUnmergedTree = true).assertIsDisplayed()

        inLibrary = false
        waitForIdle()
        onNodeWithText("Now Playing").assertIsDisplayed()

        inLibrary = true
        waitForIdle()
        onNodeWithText("Song 079", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Song 000", useUnmergedTree = true).assertDoesNotExist()
    }
}
