package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.model.AlbumRef
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SmartShuffleTest {
    private fun local(level: Int) = song("local:$level", "$level", "Artist")
    private fun plan(queue: PlaybackQueue) = planSmartShuffle(queue) { track ->
        track.title.toDoubleOrNull()?.let { sound(it, bpm = null) }
    }

    @Test fun followsPlaybackOrderAndKeepsDuplicateEntriesDistinct() {
        val queue = queueOf(local(9), local(0), local(3), local(1), local(9)).copy(
            currentIndex = 1, shuffle = true, shuffleOrder = listOf(2, 1, 0, 4, 3),
        )
        val edit = assertNotNull(plan(queue))
        assertEquals(3, edit.analysed)
        assertEquals(listOf("item-3", "item-4", "item-0"), edit.upcomingIds)
        assertEquals(listOf("item-0", "item-4", "item-3"), queue.upcoming.map { it.id })
        assertNull(plan(queueOf(local(0), local(9), local(1), local(9))))
    }

    @Test fun missingAnalysisSeparatesRunsAndAnAlreadySmoothRunNeedsNoEdit() {
        val stream = song("spotify:1", "Stream", "Artist")
        val edit = assertNotNull(plan(queueOf(local(0), local(8), local(1), stream, local(4))))
        assertEquals(listOf("item-2", "item-1", "item-3", "item-4"), edit.upcomingIds)
        assertNull(plan(queueOf(local(0), local(1), local(8))))
        assertNull(plan(queueOf(stream, local(1), local(8))))
    }

    @Test fun keepsThePlayingAlbumTogetherEvenAtTheEndOfTheWindow() {
        fun cut(level: Int, number: Int): Track = local(level).copy(album = AlbumRef("a", "Album"), trackNumber = number)
        val album = listOf(cut(0, 1), cut(9, 2), cut(1, 3))
        assertNull(plan(queueOf(album + local(2))))
        val tracks = listOf(local(0), local(9), local(1)) + List(47) { local(2) } + album
        val queue = queueOf(tracks)
        val order = assertNotNull(plan(queue)).upcomingIds
        assertEquals(queue.upcoming.drop(49).map { it.id }, order.drop(49))
        assertEquals(queue.upcoming.map { it.id }.toSet(), order.toSet())
    }

    @Test fun respectsPlayNextAndTheJoinToTheFirstSongBeyondTheWindow() {
        val pinned = listOf(QueueItem("current", local(0)), QueueItem.playNext("next", local(9)), QueueItem("end", local(1)))
        assertNull(plan(PlaybackQueue(pinned)))

        val unknown = song("spotify:1", "Stream", "Artist")
        val prefix = List(48) { QueueItem("stream-$it", unknown) } + QueueItem.playNext("anchor", local(0))
        val window = prefix + listOf(QueueItem("loud", local(9)), QueueItem("soft", local(1)))
        assertNotNull(plan(PlaybackQueue(window)))
        assertNull(plan(PlaybackQueue(window + QueueItem("tail", local(9)))))
    }

    @Test fun weakTempoAloneCannotJustifyAChange() {
        val queue = queueOf(local(100), local(140), local(101))
        assertNull(planSmartShuffle(queue) { sound(0.0, it.title.toDouble(), confidence = 0.0) })
        val edit = planSmartShuffle(queue) { sound(0.0, it.title.toDouble()) }
        assertEquals(listOf("item-2", "item-1"), edit?.upcomingIds)
    }
}
