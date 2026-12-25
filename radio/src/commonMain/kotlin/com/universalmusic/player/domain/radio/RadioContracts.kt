package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.domain.model.Track

/** A song a lane suggests. [track] is set when the lane already knows a playable copy. */
data class RadioCandidate(
    val title: String,
    /** Lead artist first. */
    val artists: List<String>,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val track: Track? = null,
)

/**
 * One source of suggestions. Returns the best first; empty when it knows nothing about [seed].
 * Throws when it could not ask (offline, rate limited), so the station can tell "nothing" from "later".
 */
interface RadioSource {
    val lane: RadioLane
    suspend fun similarTo(seed: Track): List<RadioCandidate>
}

/** Finds a playable copy of a candidate on one streaming provider; null when it has none. */
fun interface RadioTrackFinder {
    suspend fun find(candidate: RadioCandidate): Track?
}

/** What the station knows about this listener's own music. Read again for every batch. */
data class RadioLibrary(
    val local: List<Track>,
    /** Likes, hearts and played songs from any source, without [local]. */
    val known: List<Track>,
    /** Canonical ids of hearted songs. */
    val favorites: Set<String>,
    /** Newest play per canonical id. */
    val lastPlayedAtMs: Map<String, Long>,
    val features: (Track) -> TrackFeatures?,
) {
    companion object {
        val EMPTY = RadioLibrary(emptyList(), emptyList(), emptySet(), emptyMap()) { null }
    }
}

/** Answers of public lookups kept across restarts, misses included. */
interface RadioLookupCache {
    /** Null when never asked or older than [maxAgeMs]. */
    suspend fun find(key: String, maxAgeMs: Long): CachedLookup?
    suspend fun store(key: String, answerJson: String?)

    data class CachedLookup(val answerJson: String?)

    object None : RadioLookupCache {
        override suspend fun find(key: String, maxAgeMs: Long): CachedLookup? = null
        override suspend fun store(key: String, answerJson: String?) = Unit
    }
}
