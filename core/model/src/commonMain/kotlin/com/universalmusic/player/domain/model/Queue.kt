package com.universalmusic.player.domain.model

/** Bound the work and keep the rest of the listener's queue in its original order. */
const val SMART_SHUFFLE_WINDOW = 50

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

data class QueueItem(
    val id: String,
    val track: Track,
) {
    val isPlayNext: Boolean get() = id.startsWith(PLAY_NEXT_PREFIX)

    companion object {
        // Local session snapshots persist the entry ID verbatim, including how it was queued.
        private const val PLAY_NEXT_PREFIX = "next:"

        fun playNext(id: String, track: Track) = QueueItem(PLAY_NEXT_PREFIX + id, track)
    }
}

data class PlaybackQueue(
    val items: List<QueueItem> = emptyList(),
    val currentIndex: Int = 0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffleOrder: List<Int> = emptyList(),
) {
    val current: QueueItem?
        get() = items.getOrNull(effectiveIndex)

    val upcoming: List<QueueItem>
        get() {
            if (items.isEmpty()) return emptyList()
            val order = playbackOrder()
            val currentPos = order.indexOf(effectiveIndex).takeIf { it >= 0 } ?: return emptyList()
            return order.drop(currentPos + 1).mapNotNull { items.getOrNull(it) }
        }

    val history: List<QueueItem>
        get() {
            if (items.isEmpty()) return emptyList()
            val order = playbackOrder()
            val currentPos = order.indexOf(effectiveIndex).takeIf { it >= 0 } ?: return emptyList()
            return order.take(currentPos).mapNotNull { items.getOrNull(it) }
        }

    private val effectiveIndex: Int
        get() = currentIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    fun playbackOrder(): List<Int> {
        if (items.isEmpty()) return emptyList()
        return if (shuffle && shuffleOrder.size == items.size) {
            shuffleOrder
        } else {
            items.indices.toList()
        }
    }

    /** Position in [playbackOrder] for a queue entry, or -1 when it is gone. */
    fun orderIndexOf(itemId: String): Int {
        val storageIndex = items.indexOfFirst { it.id == itemId }
        if (storageIndex < 0) return -1
        return playbackOrder().indexOf(storageIndex)
    }
}
