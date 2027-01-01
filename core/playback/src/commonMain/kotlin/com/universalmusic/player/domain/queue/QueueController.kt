package com.universalmusic.player.domain.queue

import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.SMART_SHUFFLE_WINDOW
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.random.Random

/** The operation that the current undo snapshot would reverse. */
sealed interface QueueEdit {
    class Removed(val title: String) : QueueEdit
    class ClearedUpcoming(val count: Int) : QueueEdit
    class Cleared : QueueEdit
    class SmartShuffled(val count: Int) : QueueEdit
}

class QueueController(
    private val idFactory: () -> String = { randomId() },
) {
    private val _queue = MutableStateFlow(PlaybackQueue())
    val queue: StateFlow<PlaybackQueue> = _queue.asStateFlow()
    private var undoSnapshot: PlaybackQueue? = null

    private val lastEdit = MutableStateFlow<QueueEdit?>(null)
    val undoableEdit: StateFlow<QueueEdit?> = lastEdit.asStateFlow()

    private fun saveUndo(current: PlaybackQueue, edit: QueueEdit) {
        undoSnapshot = current
        lastEdit.value = edit
    }

    private fun discardUndo() {
        undoSnapshot = null
        lastEdit.value = null
    }

    fun canUndo(): Boolean = lastEdit.value != null

    /** Undo an order change without rolling back metadata or repeat changes made since. */
    fun undo(): Boolean {
        val snapshot = undoSnapshot ?: return false
        val orderOnly = lastEdit.value is QueueEdit.SmartShuffled
        discardUndo()
        _queue.value = if (orderOnly) {
            _queue.value.copy(shuffle = snapshot.shuffle, shuffleOrder = snapshot.shuffleOrder)
        } else snapshot
        return true
    }

    fun playNow(track: Track) {
        playNow(listOf(track), startIndex = 0)
    }

    fun playNow(tracks: List<Track>, startIndex: Int = 0) {
        discardUndo()
        val items = tracks.map { QueueItem(idFactory(), it) }
        if (items.isEmpty()) {
            _queue.value = PlaybackQueue()
            return
        }
        val index = startIndex.coerceIn(0, items.lastIndex)
        _queue.update { current ->
            val base = PlaybackQueue(
                items = items,
                currentIndex = index,
                shuffle = current.shuffle,
                repeat = current.repeat,
            )
            base.copy(shuffleOrder = freshShuffleOrder(base.shuffle, items.size, index))
        }
    }

    fun addToQueue(track: Track) {
        discardUndo()
        _queue.update { current ->
            val newItem = QueueItem(idFactory(), track)
            val items = current.items + newItem
            current.copy(
                items = items,
                shuffleOrder = preserveShuffleOrder(
                    previous = current,
                    newItems = items,
                    newCurrentIndex = current.currentIndex.coerceIn(0, items.lastIndex),
                    playNextId = null,
                    appendNewIds = listOf(newItem.id),
                ),
            )
        }
    }

    /** Append tracks at the tail without changing the current index (autoplay continuation); returns the new entries. */
    fun appendTracks(tracks: List<Track>): List<QueueItem> {
        if (tracks.isEmpty()) return emptyList()
        if (lastEdit.value is QueueEdit.SmartShuffled) discardUndo()
        val newItems = tracks.map { QueueItem(idFactory(), it) }
        _queue.value = withAppendedTracks(_queue.value, newItems)
        // A radio response is not a user edit. Undo must keep the returned entries, since the
        // continuation has already consumed them and will not return them again.
        undoSnapshot = undoSnapshot?.let { withAppendedTracks(it, newItems) }
        return newItems
    }

    /**
     * Take back entries a station appended, except the current one, and forget them in the undo
     * copy too, so undo cannot bring back songs from an older dial setting. Returns what left the
     * queue; an entry only undo still held was taken out by the listener.
     */
    fun removeAll(itemIds: Set<String>): List<QueueItem> {
        val live = _queue.value
        val undo = undoSnapshot
        val remaining = withoutItems(live, itemIds)
        _queue.value = remaining
        if (undo != null) {
            val remainingUndo = withoutItems(undo, itemIds)
            val edit = lastEdit.value
            when {
                // The undone edit only concerned entries that are gone now.
                remainingUndo.items.size == remaining.items.size -> discardUndo()
                edit is QueueEdit.ClearedUpcoming ->
                    saveUndo(remainingUndo, QueueEdit.ClearedUpcoming(remainingUndo.items.size - remaining.items.size))
                else -> undoSnapshot = remainingUndo
            }
        }
        return live.items - remaining.items.toSet()
    }

    private fun withoutItems(current: PlaybackQueue, itemIds: Set<String>): PlaybackQueue {
        val currentId = current.current?.id
        val items = current.items.filter { it.id !in itemIds || it.id == currentId }
        if (items.size == current.items.size) return current
        val newIndex = items.indexOfFirst { it.id == currentId }
        return current.copy(
            items = items,
            currentIndex = newIndex,
            shuffleOrder = preserveShuffleOrder(
                previous = current,
                newItems = items,
                newCurrentIndex = newIndex,
                playNextId = null,
                appendNewIds = emptyList(),
            ),
        )
    }

    private fun withAppendedTracks(current: PlaybackQueue, newItems: List<QueueItem>): PlaybackQueue {
        val items = current.items + newItems
        return current.copy(
            items = items,
            shuffleOrder = preserveShuffleOrder(
                previous = current,
                newItems = items,
                newCurrentIndex = current.currentIndex.coerceIn(0, items.lastIndex),
                playNextId = null,
                appendNewIds = newItems.map { it.id },
            ),
        )
    }

    fun playNext(track: Track) {
        discardUndo()
        _queue.update { current ->
            val newItem = QueueItem.playNext(idFactory(), track)
            val insertAt = (current.currentIndex + 1).coerceAtMost(current.items.size)
            val items = current.items.toMutableList().also { it.add(insertAt, newItem) }
            // On an empty queue the new track becomes the current entry instead of history.
            val newCurrent = when {
                current.items.isEmpty() -> 0
                insertAt <= current.currentIndex -> current.currentIndex + 1
                else -> current.currentIndex
            }
            current.copy(
                items = items,
                currentIndex = newCurrent,
                shuffleOrder = preserveShuffleOrder(
                    previous = current,
                    newItems = items,
                    newCurrentIndex = newCurrent,
                    playNextId = newItem.id,
                    appendNewIds = emptyList(),
                ),
            )
        }
    }

    /**
     * Remove [itemId]. Removing the current item moves to its successor in playback order
     * (shuffle-aware, wrapping only under Repeat All). Returns false when the current item
     * was removed and nothing follows it, so the caller should stop instead of replaying
     * whatever item the index lands on.
     */
    fun remove(itemId: String): Boolean {
        val current = _queue.value
        val index = current.items.indexOfFirst { it.id == itemId }
        if (index < 0) return true
        saveUndo(current, QueueEdit.Removed(current.items[index].track.title))
        val items = current.items.toMutableList().also { it.removeAt(index) }
        if (items.isEmpty()) {
            _queue.value = PlaybackQueue(shuffle = current.shuffle, repeat = current.repeat)
            return false
        }
        var hasSuccessor = true
        val newIndex = when {
            index < current.currentIndex -> current.currentIndex - 1
            index == current.currentIndex -> {
                val order = current.playbackOrder()
                val pos = order.indexOf(index)
                val successor = order.getOrNull(pos + 1)
                    ?: order.firstOrNull { it != index }.takeIf { current.repeat == RepeatMode.ALL }
                if (successor == null) {
                    hasSuccessor = false
                    // Nothing after the removed item: rest on its predecessor, not a random neighbour.
                    order.getOrNull(pos - 1) ?: 0
                } else {
                    successor
                }.let { if (it > index) it - 1 else it }.coerceIn(0, items.lastIndex)
            }
            else -> current.currentIndex
        }
        _queue.value = current.copy(
            items = items,
            currentIndex = newIndex,
            shuffleOrder = preserveShuffleOrder(
                previous = current,
                newItems = items,
                newCurrentIndex = newIndex,
                playNextId = null,
                appendNewIds = emptyList(),
            ),
        )
        return hasSuccessor
    }

    fun move(from: Int, to: Int) {
        _queue.update { current ->
            if (from == to || from !in current.items.indices || to !in current.items.indices) return@update current
            discardUndo()
            val items = current.items.toMutableList()
            val item = items.removeAt(from)
            items.add(to, item)
            val newCurrent = when (current.currentIndex) {
                from -> to
                in (minOf(from, to)..maxOf(from, to)) -> {
                    if (from < current.currentIndex) current.currentIndex - 1
                    else current.currentIndex + 1
                }
                else -> current.currentIndex
            }
            current.copy(
                items = items,
                currentIndex = newCurrent,
                shuffleOrder = preserveShuffleOrder(
                    previous = current,
                    newItems = items,
                    newCurrentIndex = newCurrent,
                    playNextId = null,
                    appendNewIds = emptyList(),
                ),
            )
        }
    }

    /** Move by position in [PlaybackQueue.playbackOrder] (effective upcoming/history UI). */
    fun moveInPlaybackOrder(fromOrderPos: Int, toOrderPos: Int) {
        _queue.update { current ->
            val order = current.playbackOrder().toMutableList()
            if (fromOrderPos == toOrderPos || fromOrderPos !in order.indices || toOrderPos !in order.indices) {
                return@update current
            }
            discardUndo()
            val storageFrom = order[fromOrderPos]
            val storageTo = order[toOrderPos]
            if (!current.shuffle) {
                return@update afterStorageMove(current, storageFrom, storageTo)
            }
            val moved = order.removeAt(fromOrderPos)
            order.add(toOrderPos, moved)
            current.copy(shuffleOrder = order)
        }
    }

    /**
     * Drop every entry after the current one in playback order, keeping history and the current
     * entry. Undo puts them back. False when nothing follows the current entry.
     */
    fun clearUpcoming(): Boolean {
        val current = _queue.value
        if (current.upcoming.isEmpty()) return false
        val order = current.playbackOrder()
        val currentPos = order.indexOf(current.currentIndex.coerceIn(0, current.items.lastIndex))
        val keep = order.take(currentPos + 1).toSet()
        saveUndo(current, QueueEdit.ClearedUpcoming(current.items.size - keep.size))
        val items = current.items.filterIndexed { index, _ -> index in keep }
        val currentId = current.items[current.currentIndex.coerceIn(0, current.items.lastIndex)].id
        val newIndex = items.indexOfFirst { it.id == currentId }
        _queue.value = current.copy(
            items = items,
            currentIndex = newIndex,
            shuffleOrder = preserveShuffleOrder(
                previous = current,
                newItems = items,
                newCurrentIndex = newIndex,
                playNextId = null,
                appendNewIds = emptyList(),
            ),
        )
        return true
    }

    fun clear() {
        if (_queue.value.items.isNotEmpty()) saveUndo(_queue.value, QueueEdit.Cleared())
        _queue.value = PlaybackQueue(
            shuffle = _queue.value.shuffle,
            repeat = _queue.value.repeat,
        )
    }

    /** Apply a plan for the exact queue it was computed from, leaving storage and history intact. */
    fun smartShuffle(expected: PlaybackQueue, upcomingIds: List<String>) {
        val current = _queue.value
        if (current !== expected) return
        val order = current.playbackOrder().toMutableList()
        val start = order.indexOf(current.currentIndex) + 1
        if (start == 0 || upcomingIds.size != order.size - start) return

        val window = order.subList(start, minOf(start + SMART_SHUFFLE_WINDOW, order.size))
        val remaining = window.associateByTo(mutableMapOf()) { current.items[it].id }
        var moved = 0
        upcomingIds.forEachIndexed { offset, id ->
            val previous = current.items[order[start + offset]]
            if (previous.id != id) {
                if (offset >= window.size || previous.isPlayNext) return
                moved++
            }
            if (offset < window.size) order[start + offset] = remaining.remove(id) ?: return
        }
        if (moved == 0) return
        saveUndo(current, QueueEdit.SmartShuffled(moved))
        _queue.value = current.copy(shuffle = true, shuffleOrder = order)
    }

    fun setShuffle(enabled: Boolean) {
        if (enabled || _queue.value.shuffle) discardUndo()
        _queue.update { current ->
            if (!enabled) return@update current.copy(shuffle = false, shuffleOrder = emptyList())
            current.copy(
                shuffle = true,
                shuffleOrder = freshShuffleOrder(true, current.items.size, current.currentIndex),
            )
        }
    }

    fun setRepeat(mode: RepeatMode) {
        _queue.update { it.copy(repeat = mode) }
    }

    fun nextIndex(): Int? = nextIndex(respectRepeatOne = true)

    /**
     * Next queue index for natural completion ([respectRepeatOne] = true) or manual skip
     * ([respectRepeatOne] = false). Manual skip escapes Repeat One.
     */
    fun nextIndex(respectRepeatOne: Boolean): Int? {
        val current = _queue.value
        if (current.items.isEmpty()) return null
        if (respectRepeatOne && current.repeat == RepeatMode.ONE) return current.currentIndex
        val order = current.playbackOrder()
        val pos = order.indexOf(current.currentIndex)
        val nextPos = pos + 1
        return when {
            nextPos in order.indices -> order[nextPos]
            current.repeat == RepeatMode.ALL -> order.firstOrNull()
            else -> null
        }
    }

    fun previousIndex(): Int? {
        val current = _queue.value
        if (current.items.isEmpty()) return null
        val order = current.playbackOrder()
        val pos = order.indexOf(current.currentIndex)
        val prevPos = pos - 1
        return when {
            prevPos in order.indices -> order[prevPos]
            current.repeat == RepeatMode.ALL -> order.lastOrNull()
            else -> current.currentIndex
        }
    }

    /**
     * Move the current index. When [reshuffle] is true and shuffle is on, builds a fresh
     * playback order with [index] first so a new listening start does not reuse the old
     * permutation (skips should pass [reshuffle] = false).
     */
    fun jumpTo(index: Int, reshuffle: Boolean = false) {
        _queue.update { current ->
            if (index !in current.items.indices) return@update current
            if (index != current.currentIndex && lastEdit.value is QueueEdit.SmartShuffled) discardUndo()
            if (reshuffle && current.shuffle) {
                discardUndo()
                current.copy(
                    currentIndex = index,
                    shuffleOrder = freshShuffleOrder(true, current.items.size, index),
                )
            } else {
                current.copy(currentIndex = index)
            }
        }
    }

    /** True when the next advance under Repeat All would wrap to the start of [playbackOrder]. */
    fun isWrapToStart(respectRepeatOne: Boolean): Boolean {
        val current = _queue.value
        if (current.items.isEmpty()) return false
        if (respectRepeatOne && current.repeat == RepeatMode.ONE) return false
        if (current.repeat != RepeatMode.ALL) return false
        val order = current.playbackOrder()
        val pos = order.indexOf(current.currentIndex)
        return pos >= 0 && (pos + 1) !in order.indices
    }

    fun replaceCurrentTrack(track: Track) {
        _queue.update { current ->
            if (current.items.isEmpty()) return@update current
            val items = current.items.toMutableList()
            val existing = items[current.currentIndex]
            items[current.currentIndex] = existing.copy(track = track)
            current.copy(items = items)
        }
    }

    /**
     * Replace the live queue from a persisted snapshot without regenerating entry IDs
     * or reshuffling. Used for cold-start session restore (paused; no playback).
     */
    fun restore(snapshot: PlaybackQueue) {
        discardUndo()
        if (snapshot.items.isEmpty()) {
            _queue.value = PlaybackQueue(shuffle = snapshot.shuffle, repeat = snapshot.repeat)
            return
        }
        val index = snapshot.currentIndex.coerceIn(0, snapshot.items.lastIndex)
        val shuffleOrder = when {
            !snapshot.shuffle -> emptyList()
            snapshot.shuffleOrder.size == snapshot.items.size &&
                snapshot.shuffleOrder.toSet() == snapshot.items.indices.toSet() -> snapshot.shuffleOrder
            else -> freshShuffleOrder(true, snapshot.items.size, index)
        }
        _queue.value = PlaybackQueue(
            items = snapshot.items,
            currentIndex = index,
            shuffle = snapshot.shuffle,
            repeat = snapshot.repeat,
            shuffleOrder = shuffleOrder,
        )
    }

    private fun afterStorageMove(current: PlaybackQueue, from: Int, to: Int): PlaybackQueue {
        val items = current.items.toMutableList()
        val item = items.removeAt(from)
        items.add(to, item)
        val newCurrent = when (current.currentIndex) {
            from -> to
            in (minOf(from, to)..maxOf(from, to)) -> {
                if (from < current.currentIndex) current.currentIndex - 1
                else current.currentIndex + 1
            }
            else -> current.currentIndex
        }
        return current.copy(items = items, currentIndex = newCurrent)
    }

    private fun freshShuffleOrder(shuffle: Boolean, size: Int, currentIndex: Int): List<Int> {
        if (!shuffle || size == 0) return emptyList()
        val order = (0 until size).toMutableList()
        if (order.size > 1) {
            val currentIdx = currentIndex.coerceIn(0, size - 1)
            order.remove(currentIdx)
            order.shuffle()
            order.add(0, currentIdx)
        }
        return order
    }

    /**
     * Rebuild shuffle indices from entry IDs so history (already passed in the prior order)
     * stays before current, Play next sits immediately after current, and only truly new
     * entries are shuffled into the remaining upcoming tail.
     */
    private fun preserveShuffleOrder(
        previous: PlaybackQueue,
        newItems: List<QueueItem>,
        newCurrentIndex: Int,
        playNextId: String?,
        appendNewIds: List<String>,
    ): List<Int> {
        if (!previous.shuffle || newItems.isEmpty()) {
            return freshShuffleOrder(previous.shuffle, newItems.size, newCurrentIndex)
        }
        val idToIndex = newItems.mapIndexed { index, item -> item.id to index }.toMap()
        val previousOrderIds = previous.playbackOrder().mapNotNull { previous.items.getOrNull(it)?.id }
        val previousCurrentId = previous.items.getOrNull(previous.currentIndex)?.id
        val previousCurrentPos = previousOrderIds.indexOf(previousCurrentId).takeIf { it >= 0 } ?: 0
        val historyIds = previousOrderIds
            .take(previousCurrentPos)
            .filter { it in idToIndex }
        val remainingIds = previousOrderIds
            .drop(previousCurrentPos + 1)
            .filter { it in idToIndex }
        val currentId = newItems.getOrNull(newCurrentIndex)?.id
        val known = (historyIds + listOfNotNull(currentId) + remainingIds + listOfNotNull(playNextId)).toSet()
        val brandNew = (appendNewIds + newItems.map { it.id })
            .distinct()
            .filter { it !in known && it in idToIndex }
        val upcoming = buildList {
            if (playNextId != null && playNextId in idToIndex && playNextId != currentId) {
                add(playNextId)
            }
            addAll(remainingIds.filter { it != playNextId && it != currentId })
            addAll(brandNew.shuffled().filter { it != playNextId && it != currentId })
        }
        val orderedIds = historyIds.filter { it != currentId } +
            listOfNotNull(currentId) +
            upcoming
        return orderedIds.mapNotNull { idToIndex[it] }.distinct()
            .ifEmpty { freshShuffleOrder(true, newItems.size, newCurrentIndex) }
            .let { order ->
                // Ensure every index appears exactly once.
                val missing = newItems.indices.filter { it !in order }
                order + missing.shuffled()
            }
    }
}

private fun randomId(): String {
    val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
    return buildString(16) {
        repeat(16) { append(alphabet[Random.nextInt(alphabet.length)]) }
    }
}
