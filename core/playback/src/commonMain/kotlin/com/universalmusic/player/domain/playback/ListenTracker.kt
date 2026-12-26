package com.universalmusic.player.domain.playback

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.domain.model.Track

/** A track counts as finished when the listener got within this much of its end. */
private const val LISTEN_END_SLACK_MS = 3_000L

/** Shorter listens are transitions (a tap on another song just as this one started), not skips. */
private const val MIN_RECORDED_LISTEN_MS = 1_000L

/**
 * Turns the session's now-playing stream into one [PlayEvent] per listen: a listen ends when the
 * queue moves to another entry, or when Repeat One jumps back to the start of a finished track.
 * Time counts only while playing, so pauses and buffering are not listening. Why it ended comes
 * from the session ([NowPlayingState.ended]), never from the position: a seek to the last seconds
 * followed by Next is still a skip.
 */
class ListenTracker(private val clock: () -> Long) {
    private var itemId: String? = null
    private var track: Track? = null
    private var startedAtMs: Long? = null
    private var listenedMs = 0L
    private var playingSinceMs: Long? = null
    private var positionMs = 0L
    private var durationMs: Long? = null
    private var seenEnds = 0L

    /** Feeds the next state; returns the listen it ended, if any. */
    fun observe(state: NowPlayingState): PlayEvent? {
        val now = clock()
        playingSinceMs?.let { listenedMs += (now - it).coerceAtLeast(0) }
        val end = state.ended?.takeIf { it.number > seenEnds && it.queueItemId == itemId }
        seenEnds = maxOf(seenEnds, state.ended?.number ?: 0)
        val replayed = state.queueItemId == itemId && finished() && state.positionMs + LISTEN_END_SLACK_MS < positionMs
        // Next at the end of a radio's queue leaves the song playing until its batch is in; that is no listening.
        if (end != null && playingSinceMs != null) listenedMs = (listenedMs - (now - end.decidedAtMs).coerceAtLeast(0)).coerceAtLeast(0)
        val ended = if (state.queueItemId != itemId || replayed || end != null) {
            close(end?.reason).also { itemId = state.queueItemId }
        } else {
            null
        }
        track = state.track
        positionMs = state.positionMs
        durationMs = state.durationMs ?: state.track?.durationMs
        playingSinceMs = now.takeIf { state.isPlaying }
        if (state.isPlaying && startedAtMs == null) startedAtMs = now
        // Playback resting at the very end has finished this listen. A pause or seek just before it has not.
        val restsAtEnd = !state.isPlaying && !state.buffering && atEnd(positionMs, slackMs = 0)
        return ended ?: if (restsAtEnd) close(EndReason.FINISHED) else null
    }

    private fun atEnd(position: Long, slackMs: Long = LISTEN_END_SLACK_MS): Boolean {
        val duration = durationMs?.takeIf { it > 0 } ?: return false
        return position >= duration - slackMs
    }

    private fun finished(): Boolean = atEnd(maxOf(positionMs, listenedMs))

    /** Ends the current listen; the same entry can start another one. */
    private fun close(reason: EndReason?): PlayEvent? {
        val event = startedAtMs?.let { started ->
            track?.takeIf { listenedMs >= MIN_RECORDED_LISTEN_MS }?.let {
                val event = PlayEvent(it, started, listenedMs, completed = finished())
                if (reason == null) event else event.copy(endReason = reason)
            }
        }
        startedAtMs = null
        listenedMs = 0
        return event
    }
}
