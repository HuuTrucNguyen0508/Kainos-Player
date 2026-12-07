package com.universalmusic.player.data.equalizer

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.loudness.loudnessLocationKey
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.TrackEq

/** Where a stored auto curve came from. */
enum class EqOrigin {
    /** This device analysed its own file. */
    MEASURED,

    /** Another device analysed the same file and sent the curve over Home sync. */
    SYNCED,
}

/**
 * One file's equalizer as `track_eq` keeps it. [contentLength] and [fileModifiedMs] describe the
 * file when its auto curve was made, so an unchanged file is never analysed twice. [autoOrigin] is
 * null until analysis or a sync gave the file an auto curve; a [EqOrigin.MEASURED] row with no auto
 * curve is a file analysis could not read, which stops a retry until the file changes. Locations
 * are keyed like loudness: plain paths, with `file:` URIs decoded.
 */
data class StoredEq(
    val location: String,
    val contentLength: Long?,
    val fileModifiedMs: Long?,
    val autoOrigin: EqOrigin?,
    val eq: TrackEq,
) {
    fun describes(subject: LoudnessSubject): Boolean =
        eqLocationKey(location) == eqLocationKey(subject.location) && contentLength == subject.contentLength && fileModifiedMs == subject.fileModifiedMs

    /** This device's own up-to-date analysis of [subject], which neither the pass nor a sync replaces. */
    fun measuredFor(subject: LoudnessSubject): Boolean = autoOrigin == EqOrigin.MEASURED && describes(subject)
}

/** Orders edits by stamp, then by their canonical curve so simultaneous edits converge. */
fun TrackEq.hasLaterEditThan(other: TrackEq): Boolean {
    val stamp = customEditedAtMs ?: return false
    val otherStamp = other.customEditedAtMs ?: return true
    if (stamp != otherStamp) return stamp > otherStamp
    return custom?.encode().orEmpty() > other.custom?.encode().orEmpty()
}

fun eqLocationKey(location: String): String = loudnessLocationKey(location)

interface EqStore {
    suspend fun readAll(): List<StoredEq>
    suspend fun upsert(rows: List<StoredEq>)
}

/** The curves this device holds, read synchronously by the player and written by analysis, edits and sync. */
interface EqCatalog : EqualizerLookup {
    fun stored(location: String): StoredEq?
    suspend fun record(rows: List<StoredEq>)
}
