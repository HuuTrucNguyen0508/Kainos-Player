package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.library.PersistedTrack
import com.universalmusic.player.data.library.toDomain
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.data.library.withPersistedSourcesOnly
import com.universalmusic.player.domain.model.Track

private const val QUICK_SKIP_MS = 30_000L
private const val SKIPS_TO_REFRESH = 2
private const val QUIET_SONGS = 8
private const val QUIET_CHANCE = 0.5
private const val RECENT_MIX = 10

/** A song as a batch hands it to the session. */
internal class ChosenSong(val track: Track, val keys: Set<String>, val reason: RadioReason)

/**
 * Everything a station remembers. Dials and reactions arrive from the session's thread while a
 * batch runs on another, so a batch works on a [View] and only [commit]s if nothing overtook it.
 */
internal class StationMemory(spec: RadioSpec) {
    /** What one batch reads; [ticket] is only good until the next batch, dial change or refresh. */
    class View(
        val ticket: Int,
        val spec: RadioSpec,
        /** Which rotation of the original seeds is next. */
        val turn: Int,
        val recentlyKnown: List<Boolean>,
        private val quietUntil: Map<String, List<Int>>,
        private val songsChosen: Int,
    ) {
        val lastFinished: Track? = spec.lastFinished?.toDomain()

        /** Halved per quick skip of the artist, for a few songs; a skip is never a ban. */
        fun chance(artist: String): Double =
            quietUntil[artist].orEmpty().filter { it > songsChosen }.fold(1.0) { chance, _ -> chance * QUIET_CHANCE }
    }

    private class Unheard(val id: String, val keys: Set<String>)

    /** [arrived] once any of its songs was seen queued or heard: the session did not drop it whole. */
    private class Handover(val songs: List<Unheard>, val arrived: Boolean = false)

    private val lock = Any()
    private var spec = spec
    private var ticket = 0
    private var turn = spec.played.size / UniversalRadio.BATCH
    private var songsChosen = spec.played.size
    private var quickSkips = 0
    private val quietUntil = HashMap<String, List<Int>>()

    /** Batches handed over, with the songs not known to have played yet. */
    private var unheard: List<Handover> = emptyList()

    /** Set when the session was told to drop the unheard songs, so those may be chosen again. */
    private var refreshed = false

    /** Reasons from before the last familiarity change, which must not count towards the new mix. */
    private var beforeDials: Set<String> = emptySet()

    val current: RadioSpec get() = synchronized(lock) { spec }

    /** Opens a batch for the queue holding [queuedIds]; an earlier one still running can no longer commit. */
    fun begin(queuedIds: Set<String>): View = synchronized(lock) {
        releaseDropped(queuedIds)
        View(
            ticket = ++ticket,
            spec = spec,
            turn = turn,
            recentlyKnown = spec.reasons.filterKeys { it !in beforeDials }.values.toList().takeLast(RECENT_MIX).map { it.known },
            quietUntil = HashMap(quietUntil),
            songsChosen = songsChosen,
        )
    }

    fun isCurrent(view: View): Boolean = synchronized(lock) { view.ticket == ticket }

    /** Writes down a finished batch; false, and nothing written, when it was overtaken. */
    fun commit(view: View, chosen: List<ChosenSong>): Boolean = synchronized(lock) {
        if (view.ticket != ticket) return false
        val ids = chosen.mapTo(hashSetOf()) { it.track.canonicalId }
        val reasons = LinkedHashMap(spec.reasons.filterKeys { it !in ids })
        chosen.associateTo(reasons) { it.track.canonicalId to it.reason }
        spec = spec.copy(
            reasons = reasons.newest(RadioSpec.MAX_REASONS),
            played = (spec.played + chosen.flatMap { it.keys }).distinct().takeLast(RadioSpec.MAX_PLAYED),
            dry = false,
        )
        unheard = unheard + Handover(chosen.map { Unheard(it.track.canonicalId, it.keys) })
        songsChosen += chosen.size
        turn++
        true
    }

    fun setDials(dials: RadioDials): Unit = synchronized(lock) {
        if (dials == spec.dials) return
        if (dials.familiarity != spec.dials.familiarity) beforeDials = spec.reasons.keys.toSet()
        spec = spec.copy(dials = dials)
        refresh()
    }

    /** True when the session should drop the station's unheard songs and ask again. */
    fun steer(event: PlayEvent): Boolean = synchronized(lock) {
        val id = event.track.canonicalId
        unheard = unheard.map { batch ->
            if (batch.songs.none { it.id == id }) batch else Handover(batch.songs.filter { it.id != id }, arrived = true)
        }
        val reason = spec.reasons[id] ?: return false
        val quickSkip = event.endReason == EndReason.SKIPPED && event.listenedMs < QUICK_SKIP_MS
        val finished = event.endReason == EndReason.FINISHED
        // Any other end, such as a failure or picking another song, says nothing about taste.
        if (!finished && event.endReason != EndReason.SKIPPED) return false
        when {
            finished -> react(reason, Reaction.FINISHED)
            quickSkip -> react(reason, Reaction.QUICK_SKIP)
        }
        spec = spec.copy(steering = spec.steering.copy(pathWeights = spec.steering.pathWeights.relaxed()))
        if (finished) spec = spec.copy(lastFinished = event.track.withPersistedSourcesOnly().toPersisted(event.startedAtMs))
        if (!quickSkip) {
            quickSkips = 0
            return false
        }
        event.track.identify().lead?.let { artist ->
            quietUntil[artist] = quietUntil[artist].orEmpty().filter { it > songsChosen } + (songsChosen + QUIET_SONGS)
        }
        if (++quickSkips < SKIPS_TO_REFRESH) return false
        quickSkips = 0
        refresh()
        true
    }

    /** Counts a heart on a station song once; a song from elsewhere tells the station nothing. */
    fun heart(track: PersistedTrack): Unit = synchronized(lock) {
        val reason = spec.reasons[track.canonicalId] ?: return
        val liked = spec.steering.liked
        if (liked.any { it.canonicalId == track.canonicalId }) return
        react(reason, Reaction.HEARTED)
        spec = spec.copy(steering = spec.steering.copy(liked = (liked + track).takeLast(RadioSpec.MAX_LIKED)))
    }

    private fun react(reason: RadioReason, reaction: Reaction) {
        spec = spec.copy(steering = spec.steering.copy(pathWeights = spec.steering.pathWeights.reactedTo(reason.paths, reaction)))
    }

    /** The batch found nothing the dials let through. */
    fun ranDry(view: View): Unit = synchronized(lock) {
        if (view.ticket == ticket) spec = spec.copy(dry = true)
    }

    private fun refresh() {
        ticket++
        spec = spec.copy(dry = false)
        refreshed = true
    }

    fun takenBack(tracks: List<Track>): Unit = synchronized(lock) {
        val ids = tracks.mapTo(hashSetOf()) { it.canonicalId }
        val keys = unheard.flatMap { it.songs }.filter { it.id in ids }.flatMapTo(hashSetOf()) { it.keys }
        tracks.mapTo(keys) { it.identify().key }
        spec = spec.copy(played = spec.played.filterNot(keys::contains), reasons = spec.reasons.filterKeys { it !in ids })
        unheard = unheard.map { batch -> Handover(batch.songs.filter { it.id !in ids }, arrived = true) }.filter { it.songs.isNotEmpty() }
    }

    /**
     * Gives back songs nobody could have heard: those the session dropped for a refresh, and a whole
     * batch it never queued. A single song missing from a batch was removed by the listener and
     * stays away.
     */
    private fun releaseDropped(queuedIds: Set<String>) {
        val dropped = unheard.flatMap { batch ->
            val gone = batch.songs.filter { it.id !in queuedIds }
            if (refreshed || !batch.arrived && gone.size == batch.songs.size) gone else emptyList()
        }
        if (dropped.isNotEmpty()) {
            val keys = dropped.flatMapTo(hashSetOf()) { it.keys }
            val ids = dropped.mapTo(hashSetOf()) { it.id }
            spec = spec.copy(played = spec.played.filterNot(keys::contains), reasons = spec.reasons.filterKeys { it !in ids })
        }
        unheard = unheard.map { batch -> Handover(batch.songs.filter { it.id in queuedIds }, arrived = true) }
            .filter { it.songs.isNotEmpty() }
        refreshed = false
    }

    private fun <V> Map<String, V>.newest(count: Int): Map<String, V> =
        if (size <= count) this else entries.drop(size - count).associate { it.toPair() }
}
