package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.queue.QueueController
import com.universalmusic.player.ui.components.rememberEditableTrackList
import com.universalmusic.player.ui.screens.QueueContent
import com.universalmusic.player.ui.screens.QueuePresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalTestApi::class)
class QueueGesturesTest {
    private var next = 0
    private val queue = QueueController { "entry-${next++}" }
    private val commands = mutableListOf<String>()
    private val pulses = mutableListOf<HapticFeedbackType>()
    private val feedback = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            pulses += hapticFeedbackType
        }
    }

    private fun ComposeUiTest.show(
        count: Int = 5,
        current: Int = 1,
        duplicate: Boolean = false,
        desktop: Boolean = false,
        visible: () -> Boolean = { true },
        move: (Int, Int) -> Unit = queue::moveInPlaybackOrder,
        remove: (String) -> Unit = { queue.remove(it) },
    ) {
        val tracks = localTracks(count).toMutableList()
        if (duplicate) tracks[3] = tracks[2]
        queue.playNow(tracks, current)
        setContent {
            val scope = rememberCoroutineScope()
            val actions = remember { RecordedTrackActions() }
            val presenter = remember {
                QueuePresenter(
                    queue.queue, { commands += "play $it" }, {}, queue::undo,
                    { commands += "remove $it"; remove(it) },
                    { from, to -> commands += "move $from $to"; move(from, to) },
                    { _, _ -> error("save") }, scope, MutableStateFlow(ProviderId.SPOTIFY),
                    undoableEdit = queue.undoableEdit,
                )
            }
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                TestTheme {
                    NavigationLayer(visible(), placed = visible()) {
                        QueueContent(presenter, actions.presenter, desktop, visible()) {}
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.handle(n: Int) =
        onNodeWithContentDescription("Drag to reorder Song 00$n", useUnmergedTree = true)

    @Test fun controlsHaveSeparateTargetsAndBodyHoldOnlyOpensOneMenu() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show()
            val menu = onNodeWithContentDescription("More actions for Song 002").fetchSemanticsNode().boundsInRoot
            val grip = handle(2).fetchSemanticsNode().boundsInRoot
            for (bounds in listOf(menu, grip)) assertTrue(bounds.width >= 48 && bounds.height >= 48, "$bounds")
            assertTrue(menu.right <= grip.left)
            onNodeWithText("Song 002").performTouchInput {
                down(center)
                advanceEventTime(800)
                up()
            }
            onAllNodesWithText("Move up").assertCountEquals(1)
            onNodeWithText("Remove").assertIsDisplayed()
            assertTrue(commands.isEmpty())
        }

    @Test fun handlePicksUpImmediatelyAndCommitsOnlyOnRelease() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show()
            val start = handle(2).fetchSemanticsNode().boundsInRoot.center
            val end = handle(3).fetchSemanticsNode().boundsInRoot.center
            handle(2).performTouchInput { down(center); moveBy(end - start + Offset(0f, 4f)) }
            waitForIdle()
            assertTrue(commands.isEmpty())
            assertEquals(listOf(HapticFeedbackType.GestureThresholdActivate, HapticFeedbackType.SegmentTick), pulses)
            onNodeWithText("Move up").assertDoesNotExist()
            handle(2).performTouchInput { up() }
            waitForIdle()
            assertEquals(listOf("move 2 3"), commands)
            assertEquals("entry-1", queue.queue.value.current?.id)
            onNodeWithText("Spotify radio continues after these").assertIsDisplayed()
        }

    @Test fun swipeProtectsCurrentReturnsBelowHalfAndUndoesTheSecondCopy() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show(duplicate = true)
            val original = queue.queue.value
            onNodeWithText("Song 001").performTouchInput { down(center); moveBy(Offset(-220f, 0f)); up() }
            val second = onAllNodesWithText("Song 002")[1]
            second.performTouchInput { down(center); moveBy(Offset(-160f, 0f)); up() }
            waitForIdle()
            assertTrue(commands.isEmpty(), commands.toString())
            second.performTouchInput { down(center); moveBy(Offset(-220f, 0f)) }
            onNodeWithText("Remove").assertIsDisplayed()
            assertTrue(commands.isEmpty())
            onRoot().performTouchInput { up() }
            onNodeWithText("Undo").performClick()
            waitForIdle()
            assertEquals(listOf("remove entry-3"), commands)
            assertEquals(original, queue.queue.value)
            assertTrue(pulses.isEmpty())
        }

    @Test fun menuAndAccessibilityUseTheSameEditsAndHideStaleUndo() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show()
            val actions = onNodeWithText("Song 002").fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertEquals(listOf("Move up", "Move down", "Remove"), actions.map { it.label })
            runOnIdle { actions.last().action() }
            onNodeWithText("Undo").assertIsDisplayed()
            onNodeWithContentDescription("More actions for Song 003").performClick()
            onNodeWithText("Move up").performClick()
            waitForIdle()
            onNodeWithText("Undo").assertDoesNotExist()
            assertEquals(listOf("remove entry-2", "move 2 1"), commands)
            assertTrue(!queue.undo())
            onNodeWithContentDescription("More actions for Song 001").performClick()
            onNodeWithText("Remove").performClick()
            waitForIdle()
            assertEquals("remove entry-1", commands.last())
        }

    @Test fun dragAcrossBothHeadersAndBackIsOnlyAPreview() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show()
            val start = handle(0).fetchSemanticsNode().boundsInRoot.center
            val end = handle(2).fetchSemanticsNode().boundsInRoot.center
            val delta = end - start + Offset(0f, 5f)
            handle(0).performTouchInput { down(center); moveBy(delta) }
            waitForIdle()
            assertEquals(end.y + 5, handle(0).fetchSemanticsNode().boundsInRoot.center.y, 1f)
            assertEquals(start.y, handle(1).fetchSemanticsNode().boundsInRoot.center.y, 1f)
            onRoot().performTouchInput { moveBy(-delta - Offset(0f, 1f)); up() }
            waitForIdle()
            assertTrue(commands.isEmpty(), commands.toString())
            assertEquals(5, pulses.size)
        }

    @Test fun refreshInvalidatesTheHeldOccurrence() = runDesktopComposeUiTest(width = 400, height = 850) {
        show()
        handle(2).performTouchInput { down(center); moveBy(Offset(0f, 90f)) }
        runOnIdle { queue.moveInPlaybackOrder(3, 0) }
        waitForIdle()
        onRoot().performTouchInput { up() }
        waitForIdle()
        assertTrue(commands.isEmpty(), commands.toString())
    }

    @Test fun edgeScrollStopsOnSecondPointerWithoutCommitting() =
        runDesktopComposeUiTest(width = 400, height = 560) {
            show(60, 0)
            val start = handle(2).fetchSemanticsNode().boundsInRoot.center
            mainClock.autoAdvance = false
            handle(2).performTouchInput { down(center); moveBy(Offset(0f, 530f - start.y)) }
            mainClock.advanceTimeBy(1300)
            handle(0).assertDoesNotExist()
            assertEquals(530f, handle(2).fetchSemanticsNode().boundsInRoot.center.y, 15f)
            onRoot().performTouchInput { down(1, center); up(1); up(0) }
            mainClock.advanceTimeBy(800)
            val list = onNode(hasScrollAction())
            fun position() = list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
            val stopped = position()
            mainClock.advanceTimeBy(1000)
            assertEquals(stopped, position())
            assertTrue(commands.isEmpty(), commands.toString())
            assertTrue(pulses.size > 4)
        }

    @Test fun retainedQueueReopensAtTheNewSongWithoutAnOldUndoOrDialog() =
        runDesktopComposeUiTest(width = 400, height = 560) {
            val visible = mutableStateOf(true)
            show(count = 60, visible = { visible.value })
            runOnIdle { queue.remove(queue.queue.value.items[2].id) }
            onNodeWithText("Undo").assertIsDisplayed()
            onNodeWithText("Clear").performClick()
            onNodeWithText("Clear the queue?").assertIsDisplayed()
            runOnIdle { visible.value = false }
            onNodeWithText("Clear the queue?").assertDoesNotExist()
            runOnIdle { queue.jumpTo(55) }
            waitForIdle()
            runOnIdle { visible.value = true }
            onNodeWithText("Song 056").assertIsDisplayed()
            onNodeWithText("Undo").assertDoesNotExist()
            onNodeWithText("Clear the queue?").assertDoesNotExist()
        }

    @Test fun lastCurrentIsVisibleOnEntry() = runDesktopComposeUiTest(width = 400, height = 420) {
        show(60, 59)
        onNodeWithText("Song 059").assertIsDisplayed()
    }

    @Test fun unequalRowsCrossOnlyAtTheMeasuredSongMidpoint() =
        runDesktopComposeUiTest(width = 400, height = 560) {
            val ids = listOf("small", "large")
            setContent {
                val list = rememberLazyListState()
                val edits = rememberEditableTrackList(list, ids.size)
                val modifier = edits.gestures(ids) { from, to -> commands += "move $from $to" }
                LazyColumn(modifier, state = list) {
                    items(2, key = { ids[edits.previewIndex(it, ids)] }) { slot ->
                        val id = ids[edits.previewIndex(slot, ids)]
                        Box(edits.placement(this, id).height(if (id == "large") 180.dp else 48.dp)) {
                            edits.Handle(id, id)
                        }
                    }
                }
            }
            val grip = onNodeWithContentDescription("Drag to reorder small")
            grip.performTouchInput { down(center); moveBy(Offset(0f, 113f)); up() }
            waitForIdle()
            assertTrue(commands.isEmpty())
            grip.performTouchInput { down(center); moveBy(Offset(0f, 115f)); up() }
            waitForIdle()
            assertEquals(listOf("move 0 1"), commands)
        }

    @Test fun dropAfterRemovalDismissesUndoAndChangesOnlyTheHeldEntry() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show()
            onNodeWithText("Song 004").performTouchInput { down(center); moveBy(Offset(-230f, 0f)); up() }
            onNodeWithText("Undo").assertIsDisplayed()
            handle(3).performTouchInput { down(center); moveBy(Offset(0f, -72f)); up() }
            waitForIdle()
            onNodeWithText("Undo").assertDoesNotExist()
            assertEquals(listOf("remove entry-4", "move 3 2"), commands)
            assertEquals(listOf("entry-0", "entry-1", "entry-3", "entry-2"), queue.queue.value.items.map { it.id })
        }

    @Test fun shrinkingRefreshInvalidatesALastRowDrag() = runDesktopComposeUiTest(width = 400, height = 850) {
        show()
        handle(4).performTouchInput { down(center); moveBy(Offset(0f, -150f)) }
        runOnIdle { queue.clearUpcoming() }
        waitForIdle()
        onRoot().performTouchInput { up() }
        waitForIdle()
        assertTrue(commands.isEmpty())
    }

    @Test fun removingOneEarlierSongWhileHoldingTheLastRowDoesNotPreviewPastTheEnd() = runDesktopComposeUiTest(width = 400, height = 850) {
        show()
        handle(4).performTouchInput { down(center); moveBy(Offset(0f, -150f)) }
        runOnIdle { queue.remove("entry-0") }
        waitForIdle()
        onRoot().performTouchInput { up() }
        waitForIdle()
        assertTrue(commands.isEmpty())
    }

    @Test fun edgeDropCommitsOnceAndStopsScrolling() = runDesktopComposeUiTest(width = 400, height = 560) {
        show(60, 0)
        val start = handle(2).fetchSemanticsNode().boundsInRoot.center
        mainClock.autoAdvance = false
        handle(2).performTouchInput { down(center); moveBy(Offset(0f, 530f - start.y)) }
        mainClock.advanceTimeBy(1100)
        onRoot().performTouchInput { up() }
        mainClock.advanceTimeBy(1000)
        val at = queue.queue.value.items.indexOfFirst { it.id == "entry-2" }
        assertTrue(at > 6, "$at")
        assertEquals(listOf("move 2 $at"), commands)
        val y = handle(2).fetchSemanticsNode().boundsInRoot.center.y
        mainClock.advanceTimeBy(1000)
        assertEquals(y, handle(2).fetchSemanticsNode().boundsInRoot.center.y)
    }

    @Test fun secondFingerOnAHandleCannotStealTheNextTap() = runDesktopComposeUiTest(width = 400, height = 850) {
        show()
        val grip = handle(3).fetchSemanticsNode().boundsInRoot.center
        val body = onNodeWithText("Song 002").fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput {
            down(0, body)
            down(1, grip)
            up(1)
            up(0)
        }
        waitForIdle()
        commands.clear()
        pulses.clear()
        onNodeWithText("Song 004").performTouchInput { click() }
        waitForIdle()
        assertTrue(pulses.isEmpty(), pulses.toString())
        assertEquals(listOf("play 4"), commands)
    }

    @Test fun undoSurvivesRemovingLastCurrentAtShuffleWrap() = runDesktopComposeUiTest(width = 400, height = 850) {
        show(count = 3, current = 2)
        runOnIdle {
            queue.restore(queue.queue.value.copy(shuffle = true, shuffleOrder = listOf(0, 1, 2), repeat = RepeatMode.ALL))
        }
        waitForIdle()
        val original = queue.queue.value
        onNodeWithContentDescription("More actions for Song 002").performClick()
        onNodeWithText("Remove").performClick()
        waitForIdle()
        assertTrue(queue.canUndo())
        onNodeWithText("Undo").performClick()
        waitForIdle()
        assertEquals(original, queue.queue.value)
    }

    @Test fun twoDelayedRemovalsUndoOnlyTheLatestOccurrence() = runDesktopComposeUiTest(width = 600, height = 850) {
        show(desktop = true, remove = {})
        onNodeWithContentDescription("Remove Song 002").performClick()
        onNodeWithContentDescription("Remove Song 003").performClick()
        runOnIdle { queue.remove("entry-2") }
        waitForIdle()
        val first = queue.queue.value
        onNodeWithText("Removed Song 002").assertIsDisplayed()
        runOnIdle { queue.remove("entry-3") }
        waitForIdle()
        onNodeWithText("Removed Song 003").assertIsDisplayed()
        onNodeWithText("Undo").performClick()
        waitForIdle()
        assertEquals(first, queue.queue.value)
    }

    @Test fun delayedDropKeepsTheNewSlotUntilTheOrderArrives() = runDesktopComposeUiTest(width = 400, height = 850) {
        show(move = { _, _ -> })
        val start = handle(2).fetchSemanticsNode().boundsInRoot.center
        val end = handle(3).fetchSemanticsNode().boundsInRoot.center
        mainClock.autoAdvance = false
        handle(2).performTouchInput { down(center); moveBy(end - start + Offset(0f, 4f)) }
        mainClock.advanceTimeBy(300)
        onRoot().performTouchInput { advanceEventTime(200); up() }
        mainClock.advanceTimeBy(128)
        assertEquals(start.y, handle(3).fetchSemanticsNode().boundsInRoot.center.y, 3f)
        assertEquals(end.y + 4f, handle(2).fetchSemanticsNode().boundsInRoot.center.y, 3f)
        runOnIdle { queue.moveInPlaybackOrder(2, 3) }
        mainClock.advanceTimeBy(1000)
        assertEquals(end.y, handle(2).fetchSemanticsNode().boundsInRoot.center.y, 1f)
        assertEquals(listOf("move 2 3"), commands)
    }

    @Test fun rejectedDropReturnsToThePublishedOrderWithoutRetrying() = runDesktopComposeUiTest(width = 400, height = 850) {
        show(move = { _, _ -> })
        val start = handle(2).fetchSemanticsNode().boundsInRoot.center
        val end = handle(3).fetchSemanticsNode().boundsInRoot.center
        mainClock.autoAdvance = false
        handle(2).performTouchInput { down(center); moveBy(end - start); up() }
        mainClock.advanceTimeBy(1200)
        assertEquals(start.y, handle(2).fetchSemanticsNode().boundsInRoot.center.y, 1f)
        assertEquals(end.y, handle(3).fetchSemanticsNode().boundsInRoot.center.y, 1f)
        assertEquals(listOf("move 2 3"), commands)
    }

    @Test fun releasedRemovalDoesNotSpringBackWhileWaitingForTheSession() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show(remove = {})
            val start = handle(2).fetchSemanticsNode().boundsInRoot.center.x
            mainClock.autoAdvance = false
            onNodeWithText("Song 002").performTouchInput {
                down(center)
                moveBy(Offset(-220f, 0f))
                advanceEventTime(180)
                up()
            }
            mainClock.advanceTimeBy(128)
            assertTrue(handle(2).fetchSemanticsNode().boundsInRoot.center.x <= start - 210f)
            // A rejected edit must eventually reveal the song again.
            mainClock.advanceTimeBy(1200)
            assertEquals(start, handle(2).fetchSemanticsNode().boundsInRoot.center.x, 1f)
            assertEquals(listOf("remove entry-2"), commands)
        }

    @Test fun delayedSessionRemovalKeepsUndoUntilANewerEdit() =
        runDesktopComposeUiTest(width = 400, height = 850) {
            show(remove = {})
            onNodeWithText("Song 002").performTouchInput { down(center); moveBy(Offset(-220f, 0f)); up() }
            runOnIdle { queue.remove("entry-2") }
            onNodeWithText("Undo").assertIsDisplayed()
            runOnIdle { queue.moveInPlaybackOrder(1, 2) }
            onNodeWithText("Undo").assertDoesNotExist()
        }
}
