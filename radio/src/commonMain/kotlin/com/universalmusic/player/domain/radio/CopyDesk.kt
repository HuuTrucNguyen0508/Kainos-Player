package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.library.withPersistedSourcesOnly
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track

/** What looking for a playable copy of one song came to. */
internal sealed interface CopyResult {
    class Found(val track: Track) : CopyResult
    data object Missing : CopyResult

    /** Somebody could not say; the song may still turn up in a later batch. */
    data object Unknown : CopyResult

    /** No request is left for this batch, and nothing was ready without one. */
    data object OutOfBudget : CopyResult
}

/**
 * Finds something to play for a chosen song: the listener's file, then Spotify, then YouTube. A
 * copy must be the same recording, since a wrong song is worse than a missing one.
 */
internal class CopyDesk(
    /** Best provider first, the last one being YouTube. */
    private val finders: List<RadioTrackFinder>,
    private val trace: (String) -> Unit,
) {
    /** Answers by finder and song, null being a definite "not there". Failures are never kept. */
    private val answered = HashMap<Pair<Int, String>, Track?>()

    /** One batch's allowance of requests. */
    inner class Batch(private val music: OwnMusic, private val forced: ProviderId?) {
        private var calls = 0
        private val failures = IntArray(finders.size)

        /** Copies that need no request: the listener's own, then those the lanes came with. */
        fun ready(song: StationSong): List<Track> {
            val wanted = song.identity.facts
            val own = music.matches(song.identity)
                .filter { wanted == null || standsInFor(wanted, it.identity.facts ?: return@filter false) }
                .map { it.track }
            // A lane's listing without a length may be of another version than the one the others mean.
            val listed = song.copies.filter { wanted == null || isSameSong(song, it) }
            return (own + listed).filter { rank(it) != null }.sortedBy { rank(it) }
        }

        fun readyCopy(song: StationSong): CopyResult =
            ready(song).takeIf { it.isNotEmpty() }?.let { CopyResult.Found(queued(song, it)) } ?: CopyResult.Missing

        /** True when nothing was ready and every provider has already said it does not have the song. */
        fun isNowhere(song: StationSong): Boolean = ready(song).isEmpty() && synchronized(answered) {
            finders.indices.all { index ->
                val question = index to song.id
                question in answered && answered[question]?.let(::rank) == null
            }
        }

        suspend fun copyOf(song: StationSong): CopyResult {
            val ready = ready(song)
            // A lane's own YouTube copy will do, but only when nothing better exists.
            val lastResort = ready.isNotEmpty() && rank(ready.first()) == YOUTUBE
            if (ready.isNotEmpty() && (!lastResort || forced == ProviderId.YOUTUBE_MUSIC)) return CopyResult.Found(queued(song, ready))
            var unsure = false
            for (index in finders.indices) {
                if (lastResort && index == finders.lastIndex) break
                when (val answer = ask(index, song)) {
                    is CopyResult.Found -> return CopyResult.Found(queued(song, listOf(answer.track) + ready))
                    CopyResult.Missing -> Unit
                    CopyResult.Unknown -> unsure = true
                    CopyResult.OutOfBudget -> return if (lastResort) CopyResult.Found(queued(song, ready)) else answer
                }
            }
            return when {
                lastResort -> CopyResult.Found(queued(song, ready))
                unsure -> CopyResult.Unknown
                else -> CopyResult.Missing
            }
        }

        private suspend fun ask(index: Int, song: StationSong): CopyResult {
            val question = index to song.id
            val known = synchronized(answered) { if (question in answered) Reply.Answer(answered[question]) else null }
            val track = if (known != null) known.value else {
                // A provider that is down stays down for this batch; the others still get their calls.
                if (failures[index] >= FAILURES_TO_CLOSE) return CopyResult.Unknown
                if (calls >= MAX_CALLS) return CopyResult.OutOfBudget
                calls++
                when (val reply = askAbandonably { finders[index].find(song.candidate) }) {
                    is Reply.Answer -> reply.value?.takeIf { isSameSong(song, it) }
                        .also { synchronized(answered) { answered[question] = it } }
                    is Reply.Failure -> {
                        failures[index]++
                        trace("station lookup failed: ${reply.cause.message}")
                        return CopyResult.Unknown
                    }
                }
            }
            return track?.takeIf { rank(it) != null }?.let(CopyResult::Found) ?: CopyResult.Missing
        }

        /** Null for a copy that cannot count: unplayable, or from another provider than the one forced in settings. */
        private fun rank(track: Track): Int? = track.playableSources()
            .filter { forced == null || it.provider == forced }
            .mapNotNull { source ->
                when (source.provider) {
                    // A cached YouTube download is a file, but the original recording still goes first.
                    ProviderId.LOCAL -> if (source.providerTrackId.startsWith("hearted-yt:")) YOUTUBE else LOCAL
                    ProviderId.SPOTIFY -> SPOTIFY
                    ProviderId.YOUTUBE_MUSIC -> YOUTUBE
                    ProviderId.SAMPLE -> null
                }
            }.minOrNull()

        /** The best copy, carrying the other streaming ones as fallbacks for when its service is down. */
        private fun queued(song: StationSong, copies: List<Track>): Track {
            val best = copies.first()
            val track = best.copy(
                durationMs = best.durationMs ?: song.candidate.durationMs,
                artwork = best.artwork ?: copies.firstNotNullOfOrNull { it.artwork },
            )
            // The player picks among a track's sources by quality, so a file must not carry a stream to lose to.
            if (rank(best) == LOCAL) return track
            val sources = copies.flatMap { it.playableSources() }
                .filter { it.provider != ProviderId.SAMPLE && (it.provider != ProviderId.LOCAL || it in best.sources) }
                .distinctBy { it.provider }
            return track.copy(sources = sources).withPersistedSourcesOnly()
        }
    }

    private fun isSameSong(song: StationSong, copy: Track): Boolean {
        val wanted = song.identity.facts ?: return false
        return standsInFor(wanted, copy.identify().facts ?: return false)
    }

    private companion object {
        const val MAX_CALLS = 12
        const val FAILURES_TO_CLOSE = 2
        const val LOCAL = 0
        const val SPOTIFY = 1
        const val YOUTUBE = 2
    }
}
