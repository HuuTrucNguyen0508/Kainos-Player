package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.library.PersistedTrack
import com.universalmusic.player.data.library.toDomain
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.data.library.withPersistedSourcesOnly
import com.universalmusic.player.domain.continuation.QueueContinuation
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.PlaybackTrace
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** The station may have more, but could not tell this time. The session keeps it and asks again. */
class StationUnavailableException(message: String) : Exception(message)

/**
 * Keeps a queue going with songs near the station's seeds, from whichever source holds them. Every
 * lane votes, the votes are fused into one ranking, and a few songs are drawn from it. See
 * `docs/plans/universal-radio.md`, "The station", for the rules and where the numbers come from.
 *
 * [setDials], [steer] and [heart] may be called from any thread while a batch runs. A batch they
 * overtake throws instead of returning songs chosen for the old settings, and writes nothing down.
 */
class UniversalRadio(
    spec: RadioSpec,
    sources: List<RadioSource>,
    /** Best provider first; the last is YouTube, which is only asked when no lane brought a copy. */
    finders: List<RadioTrackFinder>,
    private val library: suspend () -> RadioLibrary,
    private val clock: () -> Long,
    private val random: Random = Random.Default,
    private val trace: (String) -> Unit = { PlaybackTrace.log("Radio", it) },
    /** The only provider the listener allows in settings; null when any will do. */
    private val forcedProvider: () -> ProviderId? = { null },
    /** The station ended without ever finding a song, so the listener heard nothing of it. */
    private val onNothingFound: (RadioSpec) -> Unit = {},
) : QueueContinuation {
    private val memory = StationMemory(spec)
    private val lanes = LaneDesk(sources, trace)
    private val copies = CopyDesk(finders, trace)

    /** Two, so a reaction is heard within a few songs. */
    override val lowWater: Int = 2

    override val station: RadioSpec get() = memory.current

    fun setDials(dials: RadioDials) = memory.setDials(dials)

    /**
     * Learns from how a station song ended; other songs are ignored. True asks the session to drop
     * the station's unheard songs and ask for new ones.
     */
    fun steer(event: PlayEvent): Boolean = memory.steer(event)

    /** A heart tapped on this device while [track] was on the station. */
    fun heart(track: Track) = memory.heart(track.withPersistedSourcesOnly().toPersisted(clock()))

    /** Songs the session took out unheard may come back, also after a restart, when only it knows them. */
    override fun takenBack(tracks: List<Track>) = memory.takenBack(tracks)

    override suspend fun nextBatch(queue: PlaybackQueue): List<Track> {
        val view = memory.begin(queue.items.mapTo(hashSetOf()) { it.track.canonicalId })
        val music = OwnMusic(library(), SongIdentities.Shared)
        val batch = Batch(view, music, queue)
        val chosen = batch.choose()
        if (chosen.isEmpty()) {
            ensureCurrent(view)
            if (batch.incomplete) throw StationUnavailableException("Not every source answered, and the others had no song left")
            if (view.spec.dials.familiarity != RadioFamiliarity.MIXED) {
                // Not the end: the listener can still turn the dial back.
                memory.ranDry(view)
                throw StationUnavailableException("No song left that is ${view.spec.dials.familiarity}")
            }
            trace("station finished: every source answered and nothing is left")
            if (view.spec.played.isEmpty()) onNothingFound(view.spec)
            return emptyList()
        }
        if (!memory.commit(view, chosen)) overtaken()
        trace("station appends ${chosen.size} (${chosen.count { it.reason.known }} known) from ${batch.poolSize} suggestions")
        return chosen.map { it.track }
    }

    private fun ensureCurrent(view: StationMemory.View) {
        if (!memory.isCurrent(view)) overtaken()
    }

    private fun overtaken(): Nothing = throw StationUnavailableException("The station changed while this batch was chosen")

    /** The work of one [nextBatch], against one unchanging [view] of the station. */
    private inner class Batch(
        private val view: StationMemory.View,
        private val music: OwnMusic,
        private val queue: PlaybackQueue,
    ) {
        private val dials = view.spec.dials
        private val tuning = DistanceTuning.of(dials.distance)
        private val originals = view.spec.seeds.map { seed(it, SeedRole.ORIGINAL) }
        private val liked = view.spec.steering.liked.map { seed(it, SeedRole.LIKED) }.filter { it.id !in originals.map(StationSeed::id) }
        private val lookups = copies.Batch(music, forcedProvider())
        private val queuedIds = queue.items.mapTo(hashSetOf()) { it.track.canonicalId }
        private val usedKeys = HashSet(view.spec.played)
        private val usedFamilies = HashSet<String>()

        private val recentSkips = if (dials.familiarity == RadioFamiliarity.NEW) {
            val now = clock()
            RecentSkips(music.library.quickSkips.filter { now - it.startedAtMs in 0 until REST_MS }.map { it.recording })
        } else null
        private var lastResortAfterLookup: ChosenSong? = null
        private var copyTimeLeftMs = COPY_BUDGET_MS

        /** Something failed, timed out or was skipped for its budget, so an empty batch proves nothing. */
        var incomplete = false
            private set
        var poolSize = 0
            private set

        init {
            view.spec.played.mapTo(usedFamilies, ::songFamily)
            (queue.items.map { music.identity(it.track) } + originals.map { it.identity }).forEach {
                usedKeys += it.key
                usedFamilies += it.families
            }
        }

        suspend fun choose(): List<ChosenSong> {
            val seeds = seedsForThisTurn().toMutableList()
            var pool = poolFrom(seeds)
            val passing = passingSeeds()
            if (eligible(pool) < RUNNING_SHORT && passing.isNotEmpty()) {
                seeds += passing.first()
                pool = poolFrom(seeds)
            }
            val unasked = (originals + liked + passing).filter { it !in seeds }
            // Try the remaining seeds before bringing back a song the listener just skipped.
            val first = if (recentSkips != null && unasked.isNotEmpty()) pool.filterNot { it.resting } else pool
            val chosen = pick(first)
            if (chosen.isNotEmpty()) return chosen
            val remaining = if (unasked.isEmpty()) emptyList() else pick(poolFrom(seeds + unasked))
            return remaining.ifEmpty { listOfNotNull(lastResortAfterLookup) }
        }

        /**
         * Station songs to go on from while the seeds have too little to offer: the last one heard to
         * its end, then the newest in the queue. A file no service knows still gets a station this
         * way as long as one song could be found for it.
         */
        private fun passingSeeds(): List<StationSeed> {
            val recent = queue.items.map(QueueItem::track).filter { it.canonicalId in view.spec.reasons }.asReversed()
            return (listOfNotNull(view.lastFinished) + recent).distinctBy { it.canonicalId }
                .filter { track -> (originals + liked).none { it.id == track.canonicalId } }
                .take(PASSING_SEEDS)
                .map { StationSeed(it.withParsedArtist(), music.identity(it), SeedRole.PASSING) }
        }

        /** Two originals, taking turns when there are more, then the newest hearted songs. */
        private fun seedsForThisTurn(): List<StationSeed> {
            val asked = List(minOf(ORIGINALS_PER_BATCH, originals.size)) { originals[(view.turn * ORIGINALS_PER_BATCH + it) % originals.size] }
            return asked + liked.takeLast(SEEDS_PER_BATCH - asked.size).asReversed()
        }

        private fun seed(saved: PersistedTrack, role: SeedRole): StationSeed {
            val track = saved.toDomain()
            return StationSeed(track.withParsedArtist(), music.identity(track), role)
        }

        private suspend fun poolFrom(seeds: List<StationSeed>): List<PoolSong> {
            val answers = lanes.ask(seeds, music)
            ensureCurrent(view)
            if (answers.incomplete) incomplete = true
            val fusion = RankFusion(tuning, view.spec.steering.pathWeights)
            val deepest = answers.songs.values.maxOfOrNull { it.size } ?: 0
            var widen = 1
            while (true) {
                val pool = fusion.fuse(seeds, answers.songs, widen).filter(::isFresh).filterNot(lookups::isNowhere).mapNotNull(::classify)
                if (eligible(pool) >= RUNNING_SHORT || widen * tuning.deezerDepth >= deepest) return pool.also { poolSize = it.size }
                widen *= 2
            }
        }

        private fun isFresh(song: StationSong): Boolean = song.identity.key !in usedKeys &&
            song.identity.families.none(usedFamilies::contains) &&
            song.copies.none { it.canonicalId in queuedIds || it.canonicalId in view.spec.reasons }

        /** Null for a song the current dial has no use for. */
        private fun classify(song: StationSong): PoolSong? {
            val own = music.matches(song.identity)
            val known = own.isNotEmpty() || song.copies.any { it.canonicalId in music }
            when (dials.familiarity) {
                RadioFamiliarity.MINE -> if (!known) return null
                // Another cut of a song the listener has is not a discovery either.
                RadioFamiliarity.NEW -> if (known || music.knowsTitle(song.identity.key)) return null
                RadioFamiliarity.MIXED -> Unit
            }
            val lastPlayed = (own.map { it.track.canonicalId } + song.copies.map { it.canonicalId })
                .mapNotNull(music.library.lastPlayedAtMs::get).maxOrNull()
            val resting = lastPlayed != null && clock() - lastPlayed < REST_MS || recentSkips?.matches(song.identity) == true
            return PoolSong(song, known, resting)
        }

        private fun eligible(pool: List<PoolSong>): Int = pool.count { !it.resting }

        private suspend fun pick(pool: List<PoolSong>): List<ChosenSong> {
            val chosen = mutableListOf<ChosenSong>()
            val startedAt = clock()
            val done = withTimeoutOrNull(copyTimeLeftMs) { fill(chosen, pool) } ?: false
            copyTimeLeftMs = (copyTimeLeftMs - (clock() - startedAt).coerceAtLeast(0)).coerceAtLeast(0)
            if (!done) incomplete = true
            // Out of requests with nothing to show for it: a song that needs none still beats silence.
            if (!done && chosen.isEmpty()) fill(chosen, pool.filter { lookups.ready(it.song).isNotEmpty() }, lookUp = false)
            return chosen
        }

        /** Draws songs into [chosen] until the batch is full or the pool is dry; false when the budget ran out first. */
        private suspend fun fill(chosen: MutableList<ChosenSong>, pool: List<PoolSong>, lookUp: Boolean = true): Boolean {
            val draw = StationDraw(pool, dials, random, view::chance, tail(), view.recentlyKnown)
            while (chosen.size < BATCH) {
                val drawn = draw.next() ?: return true
                ensureCurrent(view)
                val track = when (val copy = if (lookUp) lookups.copyOf(drawn.song) else lookups.readyCopy(drawn.song)) {
                    is CopyResult.Found -> copy.track
                    CopyResult.Missing -> continue
                    CopyResult.Unknown -> {
                        incomplete = true
                        continue
                    }
                    CopyResult.OutOfBudget -> return false
                }
                if (isRepeat(track, chosen) || dials.familiarity == RadioFamiliarity.NEW && track.canonicalId in music) continue
                val identity = music.identity(track)
                val pick = ChosenSong(track, setOf(drawn.song.identity.key, identity.key), reasonFor(drawn))
                if (!drawn.resting && recentSkips?.matches(identity) == true) {
                    if (lastResortAfterLookup == null) lastResortAfterLookup = pick
                    continue
                }
                draw.accept(drawn)
                chosen += pick
            }
            return true
        }

        /** A copy can turn out to be a queued song that was suggested under another name. */
        private fun isRepeat(track: Track, chosen: List<ChosenSong>): Boolean = track.canonicalId in queuedIds ||
            track.canonicalId in view.spec.reasons || music.identity(track).key in usedKeys || chosen.any { it.track.canonicalId == track.canonicalId }

        private fun tail(): List<String?> = (queue.history + listOfNotNull(queue.current) + queue.upcoming)
            .takeLast(StationDraw.SPACING - 1).map(QueueItem::track).map { music.identity(it).lead }

        private fun reasonFor(drawn: PoolSong): RadioReason {
            val paths = drawn.song.shares.entries.sortedByDescending { it.value }.map { it.key }
            val seed = (originals + liked + passingSeeds()).firstOrNull { it.id == paths.first().seedId }
            return RadioReason(paths, seed?.track?.title.orEmpty(), drawn.known)
        }
    }

    companion object {
        /** Songs per batch. */
        internal const val BATCH = 3
        private const val SEEDS_PER_BATCH = 3
        private const val ORIGINALS_PER_BATCH = 2
        private const val RUNNING_SHORT = 12
        private const val PASSING_SEEDS = 3
        private const val COPY_BUDGET_MS = 10_000L
        private const val REST_MS = 4 * 60 * 60_000L
    }
}

/**
 * A station about [seeds], of which the first [RadioSpec.MAX_SEEDS] count. The spec holds what the
 * seeds are called and where they play, never a stream URL.
 */
fun newStation(seeds: List<Track>, nowMs: Long, dials: RadioDials = RadioDials(), title: String? = null): RadioSpec {
    val used = seeds.distinctBy { it.canonicalId }.take(RadioSpec.MAX_SEEDS)
    require(used.isNotEmpty()) { "A station needs a seed" }
    return RadioSpec(
        id = "station:$nowMs:${used.first().canonicalId}",
        title = title?.takeIf { it.isNotBlank() } ?: stationTitle(used),
        seeds = used.map { it.withPersistedSourcesOnly().toPersisted(nowMs) },
        dials = dials,
    )
}

private fun stationTitle(seeds: List<Track>): String = when (seeds.size) {
    1 -> seeds.first().title
    2 -> "${seeds[0].title} and ${seeds[1].title}"
    else -> "${seeds.first().title} and ${seeds.size - 1} more"
}
