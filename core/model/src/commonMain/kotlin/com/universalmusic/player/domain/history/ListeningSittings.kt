package com.universalmusic.player.domain.history

import com.universalmusic.player.data.history.Listen
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.domain.model.Track

/** Silence longer than this between two songs starts a new sitting. */
const val SITTING_GAP_MS = 30 * 60_000L

/** Fewer different songs than this is not worth going back to. */
const val SITTING_MIN_SONGS = 3

private const val TOP_ARTISTS = 3

/** One stretch of listening on this device, as Rewind shows it. */
data class ListeningSitting(
    /** Stays the same while the sitting is still growing. */
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    /** In the order they were heard; a song on repeat appears once per run. */
    val tracks: List<Track>,
    /** Time spent on [tracks], repeats included. */
    val listenedMs: Long,
    /** Lead artists by time heard, most first. */
    val topArtists: List<String>,
)

/**
 * Splits the history into sittings, newest first. Quick skips are left out before the gaps are
 * measured, and so are songs whose metadata is gone, since there is nothing to show or play.
 */
fun listeningSittings(log: ListenLog, limit: Int = 60): List<ListeningSitting> {
    val tracks = log.tracks.associateBy { it.canonicalId }
    val heard = log.listens
        .filter { it.counted }
        .mapNotNull { listen -> tracks[listen.canonicalId]?.let { HeardSong(listen, it) } }
        .sortedBy { it.startedAtMs }
    return heard.splitAtGaps().asReversed().asSequence()
        .filter { songs -> songs.distinctBy { it.track.canonicalId }.size >= SITTING_MIN_SONGS }
        .take(limit.coerceAtLeast(0))
        .map(::sittingOf)
        .toList()
}

private class HeardSong(listen: Listen, val track: Track) {
    val startedAtMs = listen.startedAtMs
    val listenedMs = listen.listenedMs
    val endedAtMs = startedAtMs + listenedMs
}

private fun List<HeardSong>.splitAtGaps(): List<List<HeardSong>> {
    val sittings = mutableListOf<MutableList<HeardSong>>()
    var endedAtMs = 0L
    for (song in this) {
        if (sittings.isEmpty() || song.startedAtMs - endedAtMs > SITTING_GAP_MS) sittings += mutableListOf<HeardSong>()
        sittings.last() += song
        endedAtMs = maxOf(endedAtMs, song.endedAtMs)
    }
    return sittings
}

private fun sittingOf(songs: List<HeardSong>): ListeningSitting {
    val startedAtMs = songs.first().startedAtMs
    return ListeningSitting(
        id = "sitting:$startedAtMs",
        startedAtMs = startedAtMs,
        endedAtMs = songs.maxOf { it.endedAtMs },
        tracks = songs.map { it.track }.withoutRepeats(),
        listenedMs = songs.sumOf { it.listenedMs },
        topArtists = songs
            .groupBy({ it.track.artists.firstOrNull()?.name?.trim().orEmpty() }, { it.listenedMs })
            .filterKeys { it.isNotEmpty() }
            .entries.sortedByDescending { it.value.sum() }
            .take(TOP_ARTISTS)
            .map { it.key },
    )
}

private fun List<Track>.withoutRepeats(): List<Track> =
    filterIndexed { index, track -> index == 0 || this[index - 1].canonicalId != track.canonicalId }
