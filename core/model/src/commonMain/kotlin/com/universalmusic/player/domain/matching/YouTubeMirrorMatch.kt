package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.MatchReason
import com.universalmusic.player.domain.model.Track
import kotlin.math.abs

/**
 * Picks the YouTube upload to cache for a hearted Spotify track, or null when none is the same
 * record. YouTube names songs "Artist - Song (Official Video)" on channels like "Artist - Topic",
 * so [TrackMatcher] alone rejects most real uploads; [DuplicateTracks] knows those spellings.
 * Among equally confident candidates the one closest in length wins.
 */
object YouTubeMirrorMatch {
    const val MIN_CONFIDENCE = 0.70f

    fun best(seed: Track, candidates: List<Track>, matcher: TrackMatcher = TrackMatcher()): Track? =
        candidates
            .map { confidence(seed, it, matcher) to it }
            .filter { (confidence, _) -> confidence >= MIN_CONFIDENCE }
            .maxWithOrNull(
                compareBy<Pair<Float, Track>> { it.first }.thenByDescending { durationGap(seed, it.second) },
            )
            ?.second

    fun confidence(seed: Track, candidate: Track, matcher: TrackMatcher = TrackMatcher()): Float {
        val match = matcher.match(seed, candidate)
        if (match.reason != MatchReason.NONE) return match.confidence
        // The artist's own channel or Topic upload, under the record's own title.
        if (DuplicateTracks.sameRecording(seed, candidate)) return 0.82f
        if (exactTitleAndArtists(seed, candidate)) return 0.80f
        // "Artist - Song" from a lyric or label channel, same length.
        if (DuplicateTracks.creditedUpload(seed, candidate)) return 0.74f
        return 0f
    }

    /** Thin search stubs often lack durations; exact title and artists still name the record. */
    private fun exactTitleAndArtists(seed: Track, candidate: Track): Boolean {
        val seedTitle = seed.title.trim().lowercase()
        if (seedTitle.isEmpty() || seedTitle != candidate.title.trim().lowercase()) return false
        val seedArtists = seed.artists.map { it.name.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val candidateArtists = candidate.artists.map { it.name.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        return seedArtists.isNotEmpty() && seedArtists == candidateArtists
    }

    private fun durationGap(seed: Track, candidate: Track): Long {
        val a = seed.durationMs ?: return Long.MAX_VALUE
        val b = candidate.durationMs ?: return Long.MAX_VALUE
        return abs(a - b)
    }
}
