package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.ProviderId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueuePresenterTest {
    @Test
    fun shuffledActionsFollowEntryIdentityAfterQueueChanges() = runTest {
        val song = track("Song", "Artist", provider = ProviderId.LOCAL)
        val first = QueueItem("first", song)
        val second = QueueItem("second", song)
        val third = QueueItem("third", song)
        val queue = MutableStateFlow(PlaybackQueue(
            items = listOf(first, second, third), currentIndex = 1,
            shuffle = true, shuffleOrder = listOf(2, 1, 0),
        ))
        val played = mutableListOf<Int>()
        val moves = mutableListOf<Pair<Int, Int>>()
        var savedTracks = 0
        val presenter = QueuePresenter(queue, { played += it }, {}, { false }, {},
            { from, to -> moves += from to to },
            { _, tracks -> savedTracks = tracks.size; PersistedKainosPlaylist("playlist", "Saved") },
            backgroundScope, undoableEdit = MutableStateFlow(null))
        assertEquals(listOf("third", "second", "first"),
            presenter.state.value.orderedItems.map { it.second.id })
        assertEquals(1, presenter.state.value.currentOrderPosition)

        val ids = presenter.state.value.ids
        assertTrue(presenter.drop(ids, 2, 0))
        assertEquals(listOf(2 to 0), moves)
        moves.clear()
        assertFalse(presenter.swipeRemove(ids, "second"))

        // Actions use current queue data even before the UI flow publishes the new order.
        queue.value = queue.value.copy(items = listOf(third, second, first), shuffleOrder = listOf(2, 0, 1))
        assertFalse(presenter.drop(ids, 0, 1))
        assertFalse(presenter.drop(ids, 1, 2))
        assertFalse(presenter.swipeRemove(ids, "third"))
        presenter.play("third")
        presenter.move("third", 1)
        assertEquals(listOf(0), played)
        assertEquals(listOf(1 to 2), moves)
        assertFalse(presenter.move("missing", 1))

        presenter.save("Queue")
        assertEquals(3, savedTracks)
    }

    @Test
    fun sectionRowsNeverCountAsSongsInShuffledOrder() {
        val song = track("Same", "Artist", provider = ProviderId.LOCAL)
        val items = List(3) { QueueItem("copy-$it", song) }
        for (current in 0..2) {
            val state = queueUiState(
                PlaybackQueue(items, 2 - current, shuffle = true, shuffleOrder = listOf(2, 1, 0)),
                ProviderId.SPOTIFY,
            )
            val labels = state.rows.map {
                when (it) {
                    is QueueRow.Song -> it.item.id
                    is QueueRow.Section -> it.name
                }
            }
            assertEquals(
                listOf(
                    listOf("NowPlaying", "copy-2", "UpNext", "copy-1", "copy-0", "Radio"),
                    listOf("Played", "copy-2", "NowPlaying", "copy-1", "UpNext", "copy-0", "Radio"),
                    listOf("Played", "copy-2", "copy-1", "NowPlaying", "copy-0", "Radio"),
                )[current],
                labels,
            )
            assertEquals(listOf(1, 3, 4)[current], state.currentRow)
            assertEquals(listOf(0, 1, 2), state.rows.filterIsInstance<QueueRow.Song>().map { it.position })
        }
    }
}
