package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.Track
import kotlin.math.abs

/** What two listings say about themselves; either may leave the length or the ISRC out. */
data class RecordingFacts(
    val title: String,
    /** Lead artist as credited. */
    val artist: String,
    val durationMs: Long? = null,
    val isrc: String? = null,
    /** YouTube titles often repeat the artist ("Artist - Song"), which is then dropped. */
    val fromYouTube: Boolean = false,
)

enum class RecordingVerdict {
    SAME,

    /** Title, version words and artist agree, but nothing confirms the length. */
    UNSURE,
    DIFFERENT,
}

/**
 * The one rule a station uses to call two listings the same recording. [TrackMatcher] accepts an
 * exact title, artist and album without looking at the length, which is fine for merging search
 * results but would let a station swap a studio song for another edition of it.
 *
 * A copy may stand in for a song only on [RecordingVerdict.SAME], or on UNSURE when the song itself
 * came without a length. A song counts as already played on anything but DIFFERENT.
 */
object RecordingMatch {
    /** Equal ISRCs still have to run about as long: stores mislabel edits with the album cut's code. */
    private const val ISRC_TOLERANCE_MS = 12_000L

    /** Null when the title or artist is too poor to compare. Equal keys are not proof; see [compare]. */
    fun key(facts: RecordingFacts): String? =
        DuplicateTracks.key(facts.title, facts.artist, facts.fromYouTube)

    fun compare(a: RecordingFacts, b: RecordingFacts): RecordingVerdict {
        val gap = lengthGap(a.durationMs, b.durationMs)
        val isrcA = a.isrc?.let(::normalizedIsrc)
        if (isrcA != null && isrcA == b.isrc?.let(::normalizedIsrc)) {
            if (RecordingVersions.conflict(a, b)) return RecordingVerdict.DIFFERENT
            return if (gap == null || gap <= ISRC_TOLERANCE_MS) RecordingVerdict.SAME else RecordingVerdict.DIFFERENT
        }
        val keyA = key(a) ?: return RecordingVerdict.DIFFERENT
        // Different ISRCs alone prove nothing: a reissue gets a new code for the same recording.
        return when {
            keyA != key(b) -> RecordingVerdict.DIFFERENT
            gap == null -> RecordingVerdict.UNSURE
            gap <= DuplicateTracks.DURATION_TOLERANCE_MS -> RecordingVerdict.SAME
            else -> RecordingVerdict.DIFFERENT
        }
    }

    private fun lengthGap(a: Long?, b: Long?): Long? =
        if (a == null || b == null || a <= 0 || b <= 0) null else abs(a - b)

    private fun normalizedIsrc(raw: String): String? =
        raw.filter { it.isLetterOrDigit() }.uppercase().takeIf { it.length == 12 }
}

/** Null for a track without an artist. */
fun Track.recordingFacts(): RecordingFacts? = artists.firstOrNull()?.let { lead ->
    RecordingFacts(title, lead.name, durationMs, isrc, fromYouTube = DuplicateTracks.origin(this) == DuplicateTracks.Origin.YOUTUBE)
}
