package com.universalmusic.player.domain.playback

import com.universalmusic.player.data.history.EndReason

/**
 * What ended the latest heard listen. It names the entry it belongs to, because the now-playing
 * stream conflates: an observer may first see it several entries later.
 */
data class ListenEnd(
    val queueItemId: String,
    val reason: EndReason,
    /** Counts the session's ends, so two in a row of the same entry (Repeat One) are told apart. */
    val number: Long,
    /** When that was decided, for a song that still sounded while the next one was looked for. */
    val decidedAtMs: Long,
)

/**
 * Works out why the current entry stops being heard. The first cause wins until the entry plays
 * again: a song that was stopped and replaced an hour later ended with the stop. Session thread only.
 */
internal class ListenEnding(private val clock: () -> Long) {
    private var heard = false
    private var cause: EndReason? = null
    private var decidedAtMs = 0L
    private var count = 0L

    /** End of the latest entry that was heard. One that never sounded leaves it alone. */
    var last: ListenEnd? = null
        private set

    fun heard() {
        heard = true
    }

    /** Something is taking playback away from the entry, though it may still sound for a while. */
    fun leaving(reason: EndReason) {
        if (cause != null) return
        cause = reason
        decidedAtMs = clock()
    }

    /** The entry goes on after all, so its listen does too. */
    fun staying() {
        cause = null
    }

    /** Playback has left [queueItemId], for [reason] unless an earlier cause is known. */
    fun left(queueItemId: String?, reason: EndReason): ListenEnd? {
        if (heard && queueItemId != null) {
            last = ListenEnd(queueItemId, cause ?: reason, ++count, if (cause == null) clock() else decidedAtMs)
        }
        heard = false
        cause = null
        return last
    }
}
