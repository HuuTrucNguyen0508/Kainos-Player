package com.universalmusic.player.domain.continuation

import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioSpec

/**
 * Supplies more tracks for the tail of the queue it was started with. [PlayerSession] drops it
 * as soon as other playback replaces that queue or the queue is cleared.
 */
interface QueueContinuation {
    /** Ask for a batch once this many or fewer entries remain after the current one. */
    val lowWater: Int

    /** The radio a restored session rebuilds to continue this queue; null when it cannot be rebuilt. */
    val radio: ProviderId? get() = null

    /** The station a restored session rebuilds instead of a source's [radio]; read after every batch. */
    val station: RadioSpec? get() = null

    /**
     * Tracks to append at the tail of [queue]. Empty means the continuation is finished; a failure
     * that may pass (no network, a rate limit) throws, which keeps the continuation for a retry.
     */
    suspend fun nextBatch(queue: PlaybackQueue): List<Track>

    /**
     * Songs of earlier batches that nobody heard: a station refresh removed them, or their batch
     * came too late to be queued. They may be offered again. Songs the listener removed are not
     * among them. Called between two [nextBatch] calls, never during one.
     */
    fun takenBack(tracks: List<Track>) = Unit
}
