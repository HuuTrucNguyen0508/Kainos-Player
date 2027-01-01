package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.recordingFacts
import com.universalmusic.player.domain.model.Track

private const val QUICK_SKIP_MS = 30_000L

internal fun isQuickSkip(reason: EndReason, listenedMs: Long): Boolean =
    reason == EndReason.SKIPPED && listenedMs < QUICK_SKIP_MS

data class QuickSkip(val recording: RecordingFacts, val startedAtMs: Long)

/** The log is oldest first. A later failure must neither erase a skip nor restart its clock. */
fun ListenLog.quickSkips(withIsrc: (Track) -> Track): List<QuickSkip> {
    val latest = listens.asSequence().filter { isQuickSkip(it.endReason, it.listenedMs) }
        .associate { it.canonicalId to it.startedAtMs }
    return tracks.mapNotNull { track ->
        val at = latest[track.canonicalId] ?: return@mapNotNull null
        withIsrc(track).withParsedArtist().recordingFacts()?.let { QuickSkip(it, at) }
    }
}

/** Index just this batch's recent skips. Equal names or codes narrow the search, never decide it. */
internal class RecentSkips(recordings: List<RecordingFacts>) {
    private val byKey = recordings.groupBy(RecordingMatch::key)
    private val byIsrc = recordings.filter { it.isrc != null }.groupBy { isrcKey(it.isrc) }

    fun matches(identity: SongIdentity): Boolean {
        val facts = identity.facts ?: return false
        fun same(other: RecordingFacts) = sameRecording(facts, other) == RecordingVerdict.SAME
        return byKey[identity.key].orEmpty().any(::same) ||
            isrcKey(facts.isrc)?.let { byIsrc[it].orEmpty().any(::same) } == true
    }
}
