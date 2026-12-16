package com.universalmusic.player.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.ui.components.SourceKind
import com.universalmusic.player.ui.screens.CollectionChunk
import com.universalmusic.player.ui.screens.CollectionHeader
import com.universalmusic.player.ui.screens.CollectionKind
import com.universalmusic.player.ui.screens.CollectionPresenter
import com.universalmusic.player.ui.screens.CollectionRef
import com.universalmusic.player.ui.screens.CollectionScreen
import com.universalmusic.player.ui.screens.CollectionSource
import com.universalmusic.player.ui.screens.editor
import com.universalmusic.player.ui.screens.testCollectionCatalog
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlaylistGesturesTest {
    private val repository = KainosPlaylistRepository(clock = { 1L })
    private val list = LazyListState()
    private val pulses = mutableListOf<HapticFeedbackType>()
    private val feedback = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            pulses += hapticFeedbackType
        }
    }
    private val playlist get() = repository.playlists.value.single()
    private val ids get() = playlist.entries.map { it.entryId }

    private fun ComposeUiTest.show(count: Int = 6, editable: Boolean = true) {
        val songs = localTracks(count).toMutableList()
        songs[3] = songs[1]
        songs[4] = songs[4].copy(canonicalId = "localfile:missing.flac")
        val created = repository.create("Train", songs)
        setContent {
            val scope = rememberCoroutineScope()
            val actions = remember { RecordedTrackActions() }
            val page = remember {
                val dispatcher = Dispatchers.Unconfined
                if (editable) {
                    testCollectionCatalog(dispatcher, playlists = repository.playlists,
                        playlistEditor = { repository.editor(it) { emptyList() } })
                        .open(CollectionRef.KainosPlaylist(created.id, created.title), scope)
                } else {
                    CollectionPresenter(
                        CollectionHeader(CollectionKind.Playlist, "Train", SourceKind.Spotify, "Spotify playlist"),
                        CollectionSource.Paged { CollectionChunk(songs) }, scope, dispatcher,
                        repository.editor(created.id) { emptyList() },
                    )
                }
            }
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                TestTheme {
                    CollectionScreen(
                        page, list, actions.presenter,
                        { TrackAvailabilityInfo(TrackAvailability.STREAMABLE, "Spotify", PlaybackSourceKind.SPOTIFY_STREAM, "Spotify") },
                        emptyMap(), {}, "Back", { _, _, _ -> error("Unexpected play") }, {}, {},
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.handle(n: Int, occurrence: Int = 0) =
        onAllNodesWithContentDescription("Drag to reorder Song 00$n", useUnmergedTree = true)[occurrence]

    @Test fun secondCopyMovesOnceOnReleaseWithOneTickPerSlot() = runDesktopComposeUiTest(width = 400, height = 900) {
        show()
        val before = ids
        val revision = playlist.revision
        val start = handle(1, 1).fetchSemanticsNode().boundsInRoot.center
        val end = handle(0).fetchSemanticsNode().boundsInRoot.center
        handle(1, 1).performTouchInput { down(center); moveBy(end - start - Offset(0f, 4f)) }
        waitForIdle()
        assertEquals(before, ids)
        assertEquals(listOf(HapticFeedbackType.GestureThresholdActivate) + List(3) { HapticFeedbackType.SegmentTick }, pulses)
        onNodeWithText("Move up").assertDoesNotExist()
        onRoot().performTouchInput { up() }
        waitForIdle()
        assertEquals(listOf(before[3]) + (before - before[3]), ids)
        assertEquals(revision + 1, playlist.revision)
        onNodeWithText("Missing file").assertIsDisplayed()
    }

    @Test fun bodyHoldOnlyOpensOneMenuAndControlsAreSeparate() = runDesktopComposeUiTest(width = 400, height = 900) {
        show()
        val before = playlist
        val menu = onNodeWithContentDescription("More actions for Song 002").fetchSemanticsNode().boundsInRoot
        val grip = handle(2).fetchSemanticsNode().boundsInRoot
        for (bounds in listOf(menu, grip)) assertTrue(bounds.width >= 48 && bounds.height >= 48, "$bounds")
        assertTrue(menu.right <= grip.left)
        onAllNodesWithText("Song 001")[1].performTouchInput { down(center); advanceEventTime(800); up() }
        onAllNodesWithText("Move up").assertCountEquals(1)
        onNodeWithText("Remove from playlist").assertIsDisplayed()
        assertEquals(before, playlist)
        assertEquals(listOf(HapticFeedbackType.LongPress), pulses)
    }

    @Test fun swipeAndUndoRestoreTheOccurrenceAndAccessibilityCanMoveIt() = runDesktopComposeUiTest(width = 400, height = 900) {
        show()
        val before = ids
        val second = onAllNodesWithText("Song 001")[1]
        second.performTouchInput { down(center); moveBy(Offset(-160f, 0f)); up() }
        waitForIdle()
        assertEquals(before, ids)
        second.performTouchInput { down(center); moveBy(Offset(-245f, 0f)); up() }
        waitForIdle()
        assertEquals(before - before[3], ids)
        onNodeWithText("Undo").performClick()
        waitForIdle()
        assertEquals(before, ids)
        val actions = second.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move up", "Move down", "Remove from playlist"), actions.map { it.label })
        runOnIdle { actions.first().action() }
        waitForIdle()
        assertEquals(before.toMutableList().apply { add(2, removeAt(3)) }, ids)
    }

    @Test fun grazingAHandleDuringASwipeDoesNotPickUpTheNextPress() = runDesktopComposeUiTest(width = 400, height = 900) {
        show()
        val before = playlist
        val grip = handle(2).fetchSemanticsNode().boundsInRoot.center
        val body = onNodeWithText("Song 000").fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput {
            down(0, body)
            moveBy(Offset(-75f, 0f))
            down(1, grip)
            up(1)
            up(0)
        }
        waitForIdle()
        onNodeWithContentDescription("More actions for Song 005").performTouchInput { click() }
        onNodeWithText("Move up").assertIsDisplayed()
        assertTrue(pulses.isEmpty(), pulses.toString())
        assertEquals(before, playlist)
    }

    @Test fun syncShrinkingTheListCancelsThePreview() = runDesktopComposeUiTest(width = 400, height = 900) {
        show()
        handle(5).performTouchInput { down(center); moveBy(Offset(0f, -145f)) }
        runOnIdle { repository.removeEntry(playlist.id, ids.first()) }
        val synced = playlist
        waitForIdle()
        onRoot().performTouchInput { up() }
        waitForIdle()
        assertEquals(synced, playlist)
    }

    @Test fun secondFingerCancelsEdgeScrollWithoutSaving() = runDesktopComposeUiTest(width = 400, height = 650) {
        show(60)
        val before = playlist
        val start = handle(2).fetchSemanticsNode().boundsInRoot.center
        mainClock.autoAdvance = false
        handle(2).performTouchInput { down(center); moveBy(Offset(0f, 635f - start.y)) }
        mainClock.advanceTimeBy(1300)
        assertTrue(list.firstVisibleItemIndex > 0)
        onRoot().performTouchInput { down(1, center); up(1); up(0) }
        mainClock.advanceTimeBy(800)
        val stopped = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        mainClock.advanceTimeBy(1000)
        assertEquals(stopped, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals(before, playlist)
    }

    @Test fun providerRowsHaveNoEdits() = runDesktopComposeUiTest(width = 400, height = 900) {
        show(editable = false)
        val before = playlist
        onNodeWithContentDescription("Drag to reorder Song 002").assertDoesNotExist()
        onNodeWithText("Song 002").performTouchInput { down(center); moveBy(Offset(-240f, 0f)); up() }
        onNodeWithContentDescription("More actions for Song 002").performClick()
        onNodeWithText("Move up").assertDoesNotExist()
        onNodeWithText("Remove from playlist").assertDoesNotExist()
        assertEquals(before, playlist)
    }
}
