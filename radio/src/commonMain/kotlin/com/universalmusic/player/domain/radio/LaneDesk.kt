package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.matching.TrackNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks the lanes for each seed and keeps what they answered for the station's life. Once there is
 * enough to choose from, a batch gives the others only a moment more; their answers still arrive
 * and count for the next batch.
 */
internal class LaneDesk(sources: List<RadioSource>, private val trace: (String) -> Unit) {
    private val online = sources.filter { it !is OwnMusicSource }
    private val own = sources.filterIsInstance<OwnMusicSource>()
    private val kept = LinkedHashMap<RadioPath, List<Suggestion>>()
    private val owned = HashMap<String, Suggestion>()

    /** Questions on their way, also from batches that did not wait for them. */
    private val underway = HashMap<RadioPath, Job>()
    private val spotifyTurn = Mutex()

    /** Every answer for the seeds asked about, and whether some lane could not say. */
    class Answers(val songs: Map<RadioPath, List<Suggestion>>, val incomplete: Boolean)

    suspend fun ask(seeds: List<StationSeed>, music: OwnMusic): Answers {
        val calls = online.flatMap { source -> seeds.mapNotNull { seed -> question(source, seed) } }
        withTimeoutOrNull(DEADLINE_MS) {
            val all = async { calls.joinAll() }
            while (all.isActive && answers(seeds) < ENOUGH) select { (calls.filter { it.isActive } + all).forEach { call -> call.onJoin {} } }
            if (all.isActive) withTimeoutOrNull(GRACE_MS) { all.join() }
            all.cancel()
        }
        val songs = HashMap<RadioPath, List<Suggestion>>()
        val silent = mutableListOf<RadioPath>()
        for (source in online) for (seed in seeds) {
            val path = RadioPath(source.lane, seed.id)
            when (val answer = synchronized(kept) { kept[path] }) {
                null -> silent += path
                else -> songs[path] = answer
            }
        }
        for (seed in seeds) {
            val related = relatedArtists(seed, songs)
            for (source in own) {
                val path = RadioPath(source.lane, seed.id)
                try {
                    songs[path] = clean(source.similarTo(seed.track, music, related).map { own(it, music) }, seed)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    trace("station lane ${path.key} failed: ${failure.message}")
                    silent += path
                }
            }
        }
        if (silent.isNotEmpty()) trace("station lanes without an answer: ${silent.joinToString { it.key }}")
        return Answers(songs, incomplete = silent.isNotEmpty())
    }

    /** The call asking [source] about [seed], unless its answer is already here. */
    private suspend fun question(source: RadioSource, seed: StationSeed): Job? {
        val path = RadioPath(source.lane, seed.id)
        val context = currentCoroutineContext().minusKey(Job)
        return synchronized(kept) {
            if (path in kept) return null
            underway[path]?.takeIf { it.isActive } ?: CoroutineScope(context).launch {
                val answered = withTimeoutOrNull(CALL_LIMIT_MS) {
                    // Reading a Spotify radio costs a request per song, so its seeds take turns.
                    if (source.lane == RadioLane.SPOTIFY) spotifyTurn.withLock { ask(source, seed) } else ask(source, seed)
                }
                if (answered == null) trace("station lane ${path.key} gave up")
            }.also { underway[path] = it }
        }
    }

    private fun answers(seeds: List<StationSeed>): Int = synchronized(kept) {
        val ids = seeds.map { it.id }
        kept.entries.sumOf { (path, songs) -> if (path.seedId in ids) songs.size else 0 }
    }

    /** Only an answer is kept; a failure or a timeout leaves the lane to be asked again. */
    private suspend fun ask(source: RadioSource, seed: StationSeed) {
        val path = RadioPath(source.lane, seed.id)
        when (val reply = askAbandonably { source.similarTo(seed.track) }) {
            is Reply.Answer -> clean(reply.value.mapNotNull(::suggestion), seed).let { keep(path, it) }
            is Reply.Failure -> trace("station lane ${path.key} failed: ${reply.cause.message}")
        }
    }

    /** Every hearted or helping seed adds answers, so a station left on for days drops its oldest. */
    private fun keep(path: RadioPath, songs: List<Suggestion>) = synchronized(kept) {
        if (kept.size >= MOST_KEPT) kept.remove(kept.keys.first())
        kept[path] = songs
    }

    /** Junk goes before ranks are counted, and so do the seed itself and re-uploads of it. */
    private fun clean(suggestions: List<Suggestion>, seed: StationSeed): List<Suggestion> {
        val seedTitle = bareTitle(seed.track.title, seed.identity.lead)
        return suggestions
            .filter { RadioJunk.fits(it.listing.version, seed.version) && !it.listing.neverASong && !isSeed(it, seed, seedTitle) }
            .distinctBy { it.identity.key to (it.identity.facts?.durationMs ?: 0) / 1000 }
    }

    private fun suggestion(candidate: RadioCandidate): Suggestion? = candidate.identify()?.let { Suggestion(candidate, it) }

    /** The own-music lanes name the same files batch after batch, so what was read off them is kept. */
    private fun own(candidate: RadioCandidate, music: OwnMusic): Suggestion {
        val track = requireNotNull(candidate.track) { "An own-music lane suggests songs the listener has" }
        val identity = music.identity(track)
        val read = synchronized(owned) { owned[track.canonicalId] }?.takeIf { it.identity === identity }
        return Suggestion(candidate, identity, read?.listing ?: Listing(candidate, identity.lead))
            .also { synchronized(owned) { owned[track.canonicalId] = it } }
    }

    private fun isSeed(suggestion: Suggestion, seed: StationSeed, seedTitle: String): Boolean {
        val candidate = suggestion.candidate
        val identity = suggestion.identity
        if (candidate.track?.canonicalId == seed.id || identity.families.any(seed.identity.families::contains)) return true
        val lead = seed.identity.lead
        // "Artist - Song" from a channel that is not the artist: the first part is not the song.
        val title = suggestion.listing.bareTitle.let { if (it == lead) bareTitle(candidate.title, lead) else it }
        if (title != seedTitle) return false
        // The same title by somebody else is another song, unless the upload names the seed's artist.
        return lead == null || lead in identity.credits || " $lead " in " ${TrackNormalizer.fold(candidate.title)} "
    }

    /** Artists by how prominently the services named them, for the listener's own songs by the same people. */
    private fun relatedArtists(seed: StationSeed, songs: Map<RadioPath, List<Suggestion>>): List<String> {
        val prominence = HashMap<String, Double>()
        for (source in online) songs[RadioPath(source.lane, seed.id)].orEmpty().take(RELATED_DEPTH).forEachIndexed { rank, song ->
            song.identity.lead?.let { prominence[it] = (prominence[it] ?: 0.0) + 1.0 / (10 + rank) }
        }
        return prominence.entries.sortedByDescending { it.value }.map { it.key }
    }

    private companion object {
        const val DEADLINE_MS = 8_000L

        /** With this many suggestions in, only [GRACE_MS] more is waited for the lanes still out. */
        const val ENOUGH = 20
        const val GRACE_MS = 1_500L

        /** A call nobody waits for any more still ends, or a hung service would never be asked again. */
        const val CALL_LIMIT_MS = 30_000L
        const val RELATED_DEPTH = 40
        const val MOST_KEPT = 200
    }
}
