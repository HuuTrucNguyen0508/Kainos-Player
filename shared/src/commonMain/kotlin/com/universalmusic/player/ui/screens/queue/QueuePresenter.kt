package com.universalmusic.player.ui.screens

import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.queue.QueueEdit
import com.universalmusic.player.domain.radio.SmartShufflePlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

internal sealed interface QueueRow {
    enum class Section : QueueRow { Played, NowPlaying, UpNext, Radio }
    data class Song(val item: QueueItem, val position: Int) : QueueRow
}

internal data class QueueUiState(
    val queue: PlaybackQueue,
    val orderedItems: List<Pair<Int, QueueItem>>,
    val currentOrderPosition: Int,
    /** The source whose radio plays on after the last entry; null when the queue just ends. */
    val radio: ProviderId? = null,
) {
    val ids = orderedItems.map { it.second.id }
    val rows = buildList {
        orderedItems.forEachIndexed { index, (_, item) ->
            when {
                index == currentOrderPosition -> add(QueueRow.Section.NowPlaying)
                index == 0 -> add(QueueRow.Section.Played)
                index == currentOrderPosition + 1 -> add(QueueRow.Section.UpNext)
            }
            add(QueueRow.Song(item, index))
        }
        if (radio != null) add(QueueRow.Section.Radio)
    }
    val currentRow = rows.indexOfFirst { it is QueueRow.Song && it.item.id == queue.current?.id }
    val upcomingCount: Int get() = (orderedItems.size - currentOrderPosition - 1).coerceAtLeast(0)
}

internal fun queueUiState(queue: PlaybackQueue, radio: ProviderId? = null): QueueUiState {
    val order = queue.playbackOrder()
    return QueueUiState(
        queue,
        order.mapNotNull { index -> queue.items.getOrNull(index)?.let { index to it } },
        order.indexOf(queue.currentIndex),
        radio,
    )
}

/** The footer under the queue while a radio continues it. */
internal fun radioFooterLabel(radio: ProviderId, upcomingCount: Int): String {
    val name = when (radio) {
        ProviderId.SPOTIFY -> "Spotify radio"
        ProviderId.YOUTUBE_MUSIC -> "YouTube Mix"
        else -> "Radio"
    }
    return if (upcomingCount == 0) "$name continues after this song" else "$name continues after these"
}

internal class QueuePresenter(
    private val queue: StateFlow<PlaybackQueue>,
    private val playIndex: (Int) -> Unit,
    private val clearQueue: () -> Unit,
    private val undoEdit: () -> Boolean,
    private val removeItem: (String) -> Unit,
    private val moveItem: (Int, Int) -> Unit,
    private val savePlaylist: (String, List<Track>) -> PersistedKainosPlaylist,
    scope: CoroutineScope,
    private val radio: StateFlow<ProviderId?> = MutableStateFlow(null),
    private val clearUpcomingItems: () -> Unit = {},
    private val stopRadioAction: () -> Unit = {},
    val undoableEdit: StateFlow<QueueEdit?>,
    val station: StationPresenter? = null,
    val smartShufflePlan: Flow<SmartShufflePlan?> = flowOf(null),
    private val reorder: (PlaybackQueue, List<String>) -> Unit = { _, _ -> },
) {
    // Radio state is read from the session's flow; only session calls change it.
    val state: StateFlow<QueueUiState> = combine(queue, radio, ::queueUiState)
        .stateIn(scope, SharingStarted.Eagerly, queueUiState(queue.value, radio.value))

    fun play(itemId: String) {
        val index = queue.value.items.indexOfFirst { it.id == itemId }
        if (index >= 0) playIndex(index)
    }

    fun move(itemId: String, steps: Int): Boolean {
        val current = queue.value
        val from = current.orderIndexOf(itemId)
        if (from < 0) return false
        val to = (from + steps).coerceIn(0, current.playbackOrder().lastIndex)
        if (from == to) return false
        moveItem(from, to)
        return true
    }

    // A session update can precede collection of the new UI state.
    fun drop(ids: List<String>, from: Int, to: Int): Boolean {
        if (from !in ids.indices || to !in ids.indices || ids != effectiveIds()) return false
        return move(ids[from], to - from)
    }

    private fun effectiveIds(): List<String> {
        val current = queue.value
        return current.playbackOrder().map { current.items[it].id }
    }

    fun swipeRemove(ids: List<String>, id: String): Boolean {
        if (queue.value.current?.id == id || id !in ids || ids != effectiveIds()) return false
        remove(id)
        return true
    }

    fun clear() = clearQueue()

    fun smartShuffle(plan: SmartShufflePlan) = reorder(plan.expected, plan.upcomingIds)

    fun clearUpcoming() = clearUpcomingItems()

    fun stopRadio() = stopRadioAction()
    fun undo(): Boolean = undoEdit()
    fun remove(itemId: String) = removeItem(itemId)

    fun save(name: String): String {
        val tracks = queueUiState(queue.value).orderedItems.map { it.second.track }
        val saved = savePlaylist(name.trim().ifBlank { "Queue" }, tracks)
        return "Saved \"${saved.title}\" (${saved.entries.size} tracks)"
    }

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope, bindings: RadioBindings? = null): QueuePresenter = QueuePresenter(
            queue = container.player.queueState,
            undoableEdit = container.player.undoableQueueEdit,
            playIndex = container.player::playQueueIndex,
            clearQueue = container::clearPlaybackQueue,
            undoEdit = container.player::undoQueueEdit,
            removeItem = container.player::removeFromQueue,
            moveItem = container.player::moveInPlaybackOrder,
            savePlaylist = container.kainosPlaylists::saveQueueAsPlaylist,
            scope = scope,
            radio = container.player.radio,
            station = bindings?.let { StationPresenter(it.station, container.player.queueState, it.setStationDials, scope) },
            clearUpcomingItems = container.player::clearUpcoming,
            smartShufflePlan = container.smartShufflePlan,
            reorder = container.player::smartShuffle,
            stopRadioAction = container.player::stopRadio,
        )
    }
}
