package com.universalmusic.player.domain.queue

import com.universalmusic.player.data.session.toPlaybackQueue
import com.universalmusic.player.data.session.toSessionSnapshot
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QueueControllerTest {
    @Test
    fun smartShuffleUsesEntryIdentityAndUndoRestoresOnlyThePriorOrder() {
        val song = track("Same", "Artist", provider = ProviderId.LOCAL)
        for (shuffled in listOf(false, true)) {
            val queue = QueueController()
            queue.playNow(List(5) { song })
            queue.setShuffle(shuffled)
            queue.jumpTo(queue.nextIndex()!!)
            val before = queue.queue.value
            val upcoming = before.upcoming.reversed()
            queue.smartShuffle(before, upcoming.map { it.id })

            val after = queue.queue.value
            assertTrue(after.shuffle)
            assertEquals(before.items, after.items)
            assertEquals(before.history, after.history)
            assertEquals(before.current, after.current)
            assertEquals(upcoming, after.upcoming)
            assertEquals(2, assertIs<QueueEdit.SmartShuffled>(queue.undoableEdit.value).count)

            val updated = song.copy(title = "Updated")
            queue.replaceCurrentTrack(updated)
            queue.setRepeat(RepeatMode.ALL)
            assertTrue(queue.undo())
            val restored = queue.queue.value
            assertEquals(before.shuffle, restored.shuffle)
            assertEquals(before.shuffleOrder, restored.shuffleOrder)
            assertEquals(before.upcoming, restored.upcoming)
            assertEquals(updated, restored.current?.track)
            assertEquals(RepeatMode.ALL, restored.repeat)
            assertFalse(queue.undo())
        }
    }

    @Test
    fun smartShuffleProtectsPlayNextEvenAfterAMoveAndColdRestore() {
        val song = track("Same", "Artist", provider = ProviderId.LOCAL)
        val queue = QueueController()
        queue.playNow(List(3) { song })
        queue.playNext(song)
        queue.moveInPlaybackOrder(1, 2)
        val restored = QueueController()
        restored.restore(queue.queue.value.toSessionSnapshot(positionMs = 0, nowMs = 1).toPlaybackQueue())
        val before = restored.queue.value
        val (a, pinned, b) = before.upcoming
        assertTrue(pinned.isPlayNext)
        restored.smartShuffle(before, listOf(pinned.id, a.id, b.id))
        assertEquals(before, restored.queue.value)
        assertFalse(restored.canUndo())
        restored.smartShuffle(before, listOf(b.id, pinned.id, a.id))
        assertEquals(listOf(b, pinned, a), restored.queue.value.upcoming)
    }

    @Test
    fun smartShuffleRejectsStaleInvalidOrUnchangedOrdersWithoutReplacingUndo() {
        val queue = QueueController()
        queue.playNow(List(54) { track("Same", "Artist", provider = ProviderId.LOCAL) }, startIndex = 1)
        val stale = queue.queue.value
        queue.remove(stale.items.last().id)
        val live = queue.queue.value
        val ids = live.upcoming.map { it.id }
        val valid = ids.take(50).reversed() + ids.last()
        queue.smartShuffle(stale, valid)
        for (invalid in listOf(
            ids, ids.reversed(), ids.drop(1), ids + ids.first(),
            ids.dropLast(1) + "unknown", listOf(ids[1]) + ids.drop(1),
            listOf(live.current!!.id) + ids.drop(1), listOf(live.history.single().id) + ids.drop(1),
        )) {
            queue.smartShuffle(live, invalid)
        }
        assertEquals(live, queue.queue.value)
        assertIs<QueueEdit.Removed>(queue.undoableEdit.value)
        queue.smartShuffle(live, valid)
        assertEquals(valid, queue.queue.value.upcoming.map { it.id })
        assertEquals(50, assertIs<QueueEdit.SmartShuffled>(queue.undoableEdit.value).count)
    }

    @Test
    fun smartShuffleUndoExpiresOnAdvanceOrAnotherEdit() {
        val song = track("Same", "Artist", provider = ProviderId.LOCAL)
        val queue = QueueController()
        for (change in listOf<() -> Unit>(
            { queue.jumpTo(queue.nextIndex()!!) },
            { queue.moveInPlaybackOrder(1, 2) },
            { queue.playNext(song) },
            { queue.setShuffle(false) },
            { queue.appendTracks(listOf(song)) },
        )) {
            queue.playNow(List(4) { song })
            val before = queue.queue.value
            queue.smartShuffle(before, before.upcoming.reversed().map { it.id })
            assertTrue(queue.canUndo())
            change()
            val changed = queue.queue.value
            assertNull(queue.undoableEdit.value)
            assertFalse(queue.undo())
            assertEquals(changed, queue.queue.value)
        }
    }

    @Test
    fun playNowReplacesQueue() {
        val queue = QueueController { "a" }
        queue.playNow(track("One", "A", provider = ProviderId.SPOTIFY))
        queue.playNow(track("Two", "B", provider = ProviderId.YOUTUBE_MUSIC))
        assertEquals(1, queue.queue.value.items.size)
        assertEquals("Two", queue.queue.value.current?.track?.title)
    }

    @Test
    fun playNextInsertsAfterCurrent() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.playNext(track("B", "X", provider = ProviderId.YOUTUBE_MUSIC))
        assertEquals(listOf("A", "B", "C"), queue.queue.value.items.map { it.track.title })
    }

    @Test
    fun playNextOnEmptyQueueKeepsFirstTrackCurrent() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNext(track("A", "X", provider = ProviderId.SPOTIFY))
        queue.playNext(track("B", "X", provider = ProviderId.SPOTIFY))
        queue.addToQueue(track("C", "X", provider = ProviderId.SPOTIFY))
        assertEquals(0, queue.queue.value.currentIndex)
        assertEquals("A", queue.queue.value.current?.track?.title)
        assertEquals(listOf("B", "C"), queue.queue.value.upcoming.map { it.track.title })
    }

    @Test
    fun removeAdjustsCurrentIndex() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
            startIndex = 1,
        )
        queue.remove("id-1")
        assertEquals("C", queue.queue.value.current?.track?.title)
        assertEquals(2, queue.queue.value.items.size)
    }

    @Test
    fun reorderMovesCurrentWithItem() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.move(0, 2)
        assertEquals(listOf("B", "C", "A"), queue.queue.value.items.map { it.track.title })
        assertEquals("A", queue.queue.value.current?.track?.title)
    }

    @Test
    fun dragLookupFollowsTheGrabbedItemAfterEachMove() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        val grabbed = queue.queue.value.items.first().id
        assertEquals(0, queue.queue.value.orderIndexOf(grabbed))
        queue.moveInPlaybackOrder(queue.queue.value.orderIndexOf(grabbed), 1)
        assertEquals(1, queue.queue.value.orderIndexOf(grabbed))
        val from = queue.queue.value.orderIndexOf(grabbed)
        queue.moveInPlaybackOrder(from, from + 1)
        assertEquals(listOf("B", "C", "A"), queue.queue.value.items.map { it.track.title })
        assertEquals(2, queue.queue.value.orderIndexOf(grabbed))
    }

    @Test
    fun shuffleKeepsCurrentFirstInOrder() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        assertTrue(queue.queue.value.shuffle)
        assertEquals(0, queue.queue.value.shuffleOrder.first())
    }

    @Test
    fun repeatAllWraps() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
            startIndex = 1,
        )
        queue.setRepeat(RepeatMode.ALL)
        assertEquals(0, queue.nextIndex())
    }

    @Test
    fun repeatOneStaysOnCurrent() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(track("A", "X", provider = ProviderId.SPOTIFY))
        queue.setRepeat(RepeatMode.ONE)
        assertEquals(0, queue.nextIndex())
    }

    @Test
    fun manualNextIndexEscapesRepeatOne() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setRepeat(RepeatMode.ONE)
        assertEquals(0, queue.nextIndex(respectRepeatOne = true))
        assertEquals(1, queue.nextIndex(respectRepeatOne = false))
    }

    @Test
    fun replaceCurrentTrackKeepsQueueIdentity() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(track("A", "X", provider = ProviderId.SPOTIFY))
        val originalId = queue.queue.value.current?.id
        queue.replaceCurrentTrack(track("A", "X", provider = ProviderId.YOUTUBE_MUSIC))
        assertEquals(originalId, queue.queue.value.current?.id)
        assertEquals(ProviderId.YOUTUBE_MUSIC, queue.queue.value.current?.track?.sources?.single()?.provider)
    }

    @Test
    fun playNowPreservesShuffleAndRepeat() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        queue.setRepeat(RepeatMode.ALL)

        queue.playNow(
            listOf(
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
                track("E", "X", provider = ProviderId.SPOTIFY),
            ),
            startIndex = 1,
        )

        assertTrue(queue.queue.value.shuffle)
        assertEquals(RepeatMode.ALL, queue.queue.value.repeat)
        assertEquals("D", queue.queue.value.current?.track?.title)
        assertEquals(1, queue.queue.value.shuffleOrder.first())
        assertEquals(queue.queue.value.shuffleOrder[1], queue.nextIndex())
    }

    @Test
    fun shuffleChangesSkipOrder() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        val order = queue.queue.value.shuffleOrder
        assertEquals(0, order.first())
        assertEquals(order.getOrNull(1), queue.nextIndex())
    }

    @Test
    fun nextIsNullWhenRepeatOffAtEnd() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(track("A", "X", provider = ProviderId.SPOTIFY))
        assertNull(queue.nextIndex())
    }

    @Test
    fun playNextUnderShuffleInsertsImmediatelyAfterCurrent() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        val beforeUpcoming = queue.queue.value.upcoming.map { it.track.title }
        queue.playNext(track("B", "X", provider = ProviderId.YOUTUBE_MUSIC))
        assertEquals("B", queue.queue.value.upcoming.first().track.title)
        // Prior upcoming (minus reshuffled-only brand-new) still present after B.
        assertTrue(queue.queue.value.upcoming.map { it.track.title }.containsAll(beforeUpcoming))
    }

    @Test
    fun shuffleAddDoesNotReplayHistoryEntries() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        // Force a known order: current A, then B, C, D by jumping through B.
        // Advance current to B via jump so A becomes history in shuffle order.
        val order = queue.queue.value.shuffleOrder.toMutableList()
        // Ensure A is first (current), then pin B second for a stable history after jump.
        val aIdx = 0
        val bIdx = 1
        val rest = order.filter { it != aIdx && it != bIdx }
        // Rebuild by disabling/enabling is random — instead jumpTo B after manually setting order via playNext path.
        // Simpler: play A,B,C without shuffle, enable shuffle, jump to second in shuffleOrder.
        val second = queue.queue.value.shuffleOrder[1]
        queue.jumpTo(second)
        val historyIds = queue.queue.value.history.map { it.id }
        assertTrue(historyIds.isNotEmpty())
        queue.addToQueue(track("E", "X", provider = ProviderId.SPOTIFY))
        val historyAfter = queue.queue.value.history.map { it.id }
        assertEquals(historyIds, historyAfter)
        assertTrue(queue.queue.value.upcoming.any { it.track.title == "E" })
        assertTrue(queue.queue.value.history.none { it.track.title == "E" })
    }

    @Test
    fun removeUnderShuffleKeepsRemainingUpcomingIdentity() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        val upcomingIds = queue.queue.value.upcoming.map { it.id }
        val removeId = upcomingIds.first()
        queue.remove(removeId)
        assertTrue(queue.queue.value.items.none { it.id == removeId })
        assertEquals(
            upcomingIds.drop(1).toSet(),
            queue.queue.value.upcoming.map { it.id }.toSet(),
        )
    }

    @Test
    fun jumpToWithoutReshuffleKeepsShuffleOrder() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        val order = queue.queue.value.shuffleOrder
        val second = order[1]
        queue.jumpTo(second)
        assertEquals(order, queue.queue.value.shuffleOrder)
        assertEquals(second, queue.queue.value.currentIndex)
    }

    @Test
    fun jumpToWithReshufflePinsNewCurrentFirst() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
                track("D", "X", provider = ProviderId.SPOTIFY),
                track("E", "X", provider = ProviderId.SPOTIFY),
                track("F", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        queue.jumpTo(4, reshuffle = true)
        assertEquals(4, queue.queue.value.shuffleOrder.first())
        assertEquals(4, queue.queue.value.currentIndex)
        assertEquals(6, queue.queue.value.shuffleOrder.distinct().size)
    }

    @Test
    fun isWrapToStartWhenAtEndOfShuffleWithRepeatAll() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        queue.setRepeat(RepeatMode.ALL)
        val last = queue.queue.value.shuffleOrder.last()
        queue.jumpTo(last)
        assertTrue(queue.isWrapToStart(respectRepeatOne = true))
        assertEquals(queue.queue.value.shuffleOrder.first(), queue.nextIndex())
    }

    @Test
    fun upcomingReflectsPlaybackOrderNotStorageOrderWhenShuffled() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.setShuffle(true)
        val orderTitles = queue.queue.value.playbackOrder().map { queue.queue.value.items[it].track.title }
        val upcomingTitles = queue.queue.value.upcoming.map { it.track.title }
        assertEquals(orderTitles.drop(1), upcomingTitles)
    }

    @Test
    fun appendTracksKeepsCurrentAndExtendsTailAfterManualPlayNext() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        queue.playNext(track("Manual", "X", provider = ProviderId.YOUTUBE_MUSIC))
        queue.appendTracks(
            listOf(
                track("Auto1", "X", provider = ProviderId.YOUTUBE_MUSIC),
                track("Auto2", "X", provider = ProviderId.YOUTUBE_MUSIC),
            ),
        )
        assertEquals(
            listOf("A", "Manual", "B", "Auto1", "Auto2"),
            queue.queue.value.items.map { it.track.title },
        )
        assertEquals(0, queue.queue.value.currentIndex)
        assertEquals(1, queue.nextIndex(respectRepeatOne = false))
    }

    @Test
    fun removeAndClearCanBeUndone() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
        )
        val secondId = queue.queue.value.items[1].id
        queue.remove(secondId)
        assertEquals(listOf("A"), queue.queue.value.items.map { it.track.title })
        assertTrue(queue.undo())
        assertEquals(listOf("A", "B"), queue.queue.value.items.map { it.track.title })
        assertFalse(queue.canUndo())

        queue.clear()
        assertTrue(queue.queue.value.items.isEmpty())
        assertTrue(queue.undo())
        assertEquals(listOf("A", "B"), queue.queue.value.items.map { it.track.title })
    }

    @Test
    fun removingCurrentUnderShuffleMovesToShuffleSuccessor() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow((1..6).map { track("T$it", "X", provider = ProviderId.SPOTIFY) }, startIndex = 0)
        queue.setShuffle(true)
        val before = queue.queue.value
        val order = before.playbackOrder()
        val expectedNextId = before.items[order[1]].id

        assertTrue(queue.remove(before.current!!.id))

        assertEquals(expectedNextId, queue.queue.value.current?.id)
    }

    @Test
    fun removingFinalCurrentWithoutRepeatReportsNoSuccessor() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
            ),
            startIndex = 1,
        )

        assertFalse(queue.remove(queue.queue.value.current!!.id))
        assertEquals("A", queue.queue.value.current?.track?.title)
    }

    @Test
    fun removingFinalCurrentUnderRepeatAllWrapsToStart() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(
            listOf(
                track("A", "X", provider = ProviderId.SPOTIFY),
                track("B", "X", provider = ProviderId.SPOTIFY),
                track("C", "X", provider = ProviderId.SPOTIFY),
            ),
            startIndex = 2,
        )
        queue.setRepeat(RepeatMode.ALL)

        assertTrue(queue.remove(queue.queue.value.current!!.id))
        assertEquals("A", queue.queue.value.current?.track?.title)
    }

    @Test
    fun clearUpcomingKeepsHistoryAndTheCurrentTrackAndUndoBringsTheRestBack() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(listOf("A", "B", "C", "D", "E").map { track(it, "X", provider = ProviderId.SPOTIFY) }, startIndex = 2)
        val before = queue.queue.value

        assertTrue(queue.clearUpcoming())

        assertEquals(listOf("A", "B", "C"), queue.queue.value.items.map { it.track.title })
        assertEquals("C", queue.queue.value.current?.track?.title)
        assertEquals(emptyList(), queue.queue.value.upcoming)
        assertFalse(queue.clearUpcoming(), "nothing left to clear")
        assertTrue(queue.undo())
        assertEquals(before, queue.queue.value)
    }

    @Test
    fun clearUpcomingUnderShuffleFollowsThePlaybackOrder() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        queue.playNow(listOf("A", "B", "C", "D", "E").map { track(it, "X", provider = ProviderId.SPOTIFY) })
        queue.setShuffle(true)
        // Walk two steps into the shuffled order so there is history, a current track and a tail.
        repeat(2) { queue.jumpTo(queue.nextIndex()!!) }
        val order = queue.queue.value.playbackOrder().map { queue.queue.value.items[it].track.title }
        val playedAndCurrent = order.take(3)

        queue.clearUpcoming()

        val after = queue.queue.value
        assertEquals(playedAndCurrent, after.playbackOrder().map { after.items[it].track.title })
        assertEquals(playedAndCurrent.last(), after.current?.track?.title)
        assertEquals(emptyList(), after.upcoming)
    }
    @Test
    fun radioRefillPreservesTheUndoNoticeButNewUserEditsInvalidateIt() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        val song = track("Same song", "X", provider = ProviderId.SPOTIFY)
        for (edit in listOf<() -> Unit>(
            { queue.addToQueue(song) },
            { queue.playNext(song) },
            { queue.setShuffle(true) },
        )) {
            queue.playNow(List(3) { song })
            queue.remove(queue.queue.value.items.last().id)
            val removed = queue.undoableEdit.value
            assertTrue(removed is QueueEdit.Removed)
            queue.appendTracks(listOf(song))
            assertTrue(removed === queue.undoableEdit.value)
            edit()
            assertNull(queue.undoableEdit.value)
            assertFalse(queue.undo())
        }
    }

    @Test
    fun undoClearUpcomingKeepsRefilledEntryIdentityUnderShuffle() {
        var n = 0
        val queue = QueueController { "id-${n++}" }
        val song = track("Same song", "X", provider = ProviderId.SPOTIFY)
        queue.playNow(List(5) { song })
        queue.setShuffle(true)
        queue.jumpTo(queue.nextIndex()!!)
        queue.playNext(song)
        queue.setRepeat(RepeatMode.ALL)
        val before = queue.queue.value
        val oldOrder = before.playbackOrder().map { before.items[it].id }
        queue.clearUpcoming()
        queue.appendTracks(listOf(song))
        val fresh = queue.queue.value.items.last()
        assertTrue(queue.undo())
        val after = queue.queue.value
        assertEquals(before.items + fresh, after.items)
        assertEquals(oldOrder + fresh.id, after.playbackOrder().map { after.items[it].id })
        assertEquals(before.current?.id, after.current?.id)
        assertEquals(before.upcoming.first().id, after.upcoming.first().id, "Play next keeps its entry identity")
        queue.jumpTo(after.playbackOrder().last())
        assertTrue(queue.isWrapToStart(respectRepeatOne = false))
        queue.jumpTo(queue.nextIndex(false)!!, reshuffle = true)
        assertEquals(queue.queue.value.currentIndex, queue.queue.value.playbackOrder().first())
    }


    @Test
    fun onlyAChangedMoveSupersedesRemovalUndo() {
        for (shuffled in listOf(false, true)) {
            for (playbackOrder in listOf(false, true)) {
                var id = 0
                val controller = QueueController { "id-${id++}" }
                val move = if (playbackOrder) controller::moveInPlaybackOrder else controller::move
                controller.playNow(List(4) { track("Same", "Artist", provider = ProviderId.LOCAL) })
                controller.setShuffle(shuffled)
                val original = controller.queue.value
                controller.remove("id-2")
                move(-1, 0)
                move(0, 3)
                move(1, 1)
                assertTrue(controller.undo())
                assertEquals(original, controller.queue.value)

                controller.remove("id-2")
                move(0, 2)
                val moved = controller.queue.value
                assertEquals(original.current, moved.current)
                assertFalse(controller.undo(), "shuffle=$shuffled playbackOrder=$playbackOrder")
                assertEquals(moved, controller.queue.value)
            }
        }
    }
}
