package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.model.Track

/** What a [RadioDistance] changes about ranking and drawing. The numbers come from the benchmark simulation. */
internal enum class DistanceTuning(
    /** Added to every rank: higher flattens the lead of the first suggestions. */
    val k: Double,
    val depth: Int,
    val deezerDepth: Int,
    /** Songs are drawn with probability proportional to score ^ gamma. */
    val gamma: Double,
    val seedArtistFactor: Double,
    /** Deezer knows the artist, not the song, and lists the seed's own artist first. */
    val deezerSeedArtistSongs: Int,
) {
    CLOSE(k = 12.0, depth = 15, deezerDepth = 12, gamma = 2.5, seedArtistFactor = 1.0, deezerSeedArtistSongs = 2),
    BALANCED(k = 20.0, depth = 30, deezerDepth = 20, gamma = 1.8, seedArtistFactor = 0.85, deezerSeedArtistSongs = 2),
    FAR(k = 35.0, depth = 50, deezerDepth = 35, gamma = 1.0, seedArtistFactor = 0.5, deezerSeedArtistSongs = 1),
    ;

    fun depthOf(lane: RadioLane): Int = if (lane == RadioLane.DEEZER) deezerDepth else depth

    companion object {
        fun of(distance: RadioDistance): DistanceTuning = when (distance) {
            RadioDistance.CLOSE -> CLOSE
            RadioDistance.BALANCED -> BALANCED
            RadioDistance.FAR -> FAR
        }
    }
}

/** One lane's suggestion with what the station compares it by. */
internal class Suggestion(
    val candidate: RadioCandidate,
    val identity: SongIdentity,
    val listing: Listing = Listing(candidate, identity.lead),
)

/** What the wording of a listing gives away. */
internal class Listing(candidate: RadioCandidate, lead: String?) {
    val version = RadioJunk.version(candidate.title, candidate.artists, candidate.durationMs)
    val neverASong = RadioJunk.isNeverASong(candidate.title, candidate.artists)
    val bareTitle = bareTitle(candidate.title, lead)
}

internal enum class SeedRole {
    ORIGINAL,

    /** A station song the listener hearted. */
    LIKED,

    /** The last finished song, helping out for one batch while suggestions are short. */
    PASSING,
}

internal class StationSeed(val track: Track, val identity: SongIdentity, val role: SeedRole) {
    val id: String get() = track.canonicalId
    val version = RadioJunk.version(track.title, track.artists.map { it.name }, track.durationMs)
}

/** One song after joining every lane that suggested it. */
internal class StationSong(
    val candidate: RadioCandidate,
    val identity: SongIdentity,
    /** What each route added to [score]; each is steered on its own. */
    val shares: Map<RadioPath, Double>,
    /** Copies the lanes themselves came with. */
    val copies: List<Track>,
) {
    val score: Double = shares.values.sum()

    /** Tells two lengths of one title apart, so a missing copy of one says nothing about the other. */
    val id: String = "${identity.key}$KEY_SEPARATOR${(identity.facts?.durationMs ?: 0) / 1000}"
}

/** Weighted reciprocal rank fusion of every lane's answer for every seed. */
internal class RankFusion(private val tuning: DistanceTuning, private val steering: Map<String, Double>) {
    /** [answers] are free of junk, best first. [widen] reads that many times deeper when songs run short. */
    fun fuse(seeds: List<StationSeed>, answers: Map<RadioPath, List<Suggestion>>, widen: Int = 1): List<StationSong> {
        val lists = seeds.flatMap { seed -> listsFor(seed, answers) }
        val balance = balanceSeeds(seeds.map { it.role }, seeds.map { seed -> lists.filter { it.seed === seed }.sumOf { it.weight } })
        val votes = lists.flatMap { list ->
            val factor = balance[seeds.indexOf(list.seed)]
            val byArtist = HashMap<String, Int>()
            list.songs.take(tuning.depthOf(list.path.lane) * widen).mapIndexed { index, suggestion ->
                val lead = suggestion.identity.lead
                val repeats = if (lead == null) 0 else (byArtist[lead] ?: 0).also { byArtist[lead] = it + 1 }
                var score = factor * list.weight / (tuning.k + index + 1) / (1 + ARTIST_REPEAT * repeats)
                if (lead != null && lead == list.seed.identity.lead) score *= tuning.seedArtistFactor
                if (list.seed.version.nightcore && suggestion.listing.version.fast) score *= NIGHTCORE_PREFERENCE
                Vote(list.path, suggestion, score)
            }
        }
        return join(votes).sortedByDescending { it.score }
    }

    private class RankedList(val path: RadioPath, val seed: StationSeed, val weight: Double, val songs: List<Suggestion>)

    private fun listsFor(seed: StationSeed, answers: Map<RadioPath, List<Suggestion>>): List<RankedList> {
        val given = RadioLane.entries.mapNotNull { lane ->
            RadioPath(lane, seed.id).let { path -> answers[path]?.takeIf { it.isNotEmpty() }?.let { path to it } }
        }
        return given.mapNotNull { (path, songs) ->
            val othersOnline = given.any { it.first.lane.online && it.first.lane != path.lane }
            val kept = if (path.lane == RadioLane.DEEZER) deezerSongs(songs, seed, othersOnline) else songs
            val weight = laneWeight(path.lane, anyOnline = othersOnline || path.lane.online) * (steering[path.key] ?: 1.0)
            if (kept.isEmpty()) null else RankedList(path, seed, weight, kept)
        }
    }

    private fun deezerSongs(songs: List<Suggestion>, seed: StationSeed, othersOnline: Boolean): List<Suggestion> {
        val artist = seed.identity.lead ?: return songs
        // So short a radio is only the artist's own few songs, which says nothing about the seed.
        if (othersOnline && songs.size < SHORT_RADIO && songs.all { it.identity.lead == artist }) return emptyList()
        if (!othersOnline && songs.all { it.identity.lead == artist }) return songs
        var own = 0
        return songs.filter { it.identity.lead != artist || ++own <= tuning.deezerSeedArtistSongs }
    }

    private class Vote(val path: RadioPath, val suggestion: Suggestion, val score: Double)

    private class Group(var facts: RecordingFacts?) {
        val votes = mutableListOf<Vote>()
    }

    /** One group per recording: the same name, split where known lengths conflict. */
    private fun join(votes: List<Vote>): List<StationSong> {
        val byKey = LinkedHashMap<String, MutableList<Group>>()
        val byIsrc = HashMap<String, MutableSet<Group>>()
        // Listings with a length first, so one without cannot bridge two different cuts.
        for (vote in votes.sortedBy { (it.suggestion.identity.facts?.durationMs ?: 0) <= 0 }) {
            val identity = vote.suggestion.identity
            val facts = identity.facts
            val isrc = isrcKey(facts?.isrc)
            val sameName = byKey.getOrPut(identity.key) { mutableListOf() }
            val group = sameName.firstOrNull { it.accepts(facts) }
                ?: isrc?.let(byIsrc::get)?.firstOrNull { it.accepts(facts) }
                ?: Group(facts).also(sameName::add)
            group.votes += vote
            if (isrc != null) byIsrc.getOrPut(isrc) { linkedSetOf() }.add(group)
            if (isrc != null && isrcKey(group.facts?.isrc) == null) group.facts = group.facts?.copy(isrc = isrc)
        }
        return byKey.values.flatten().map(::songOf)
    }

    private fun Group.accepts(other: RecordingFacts?): Boolean {
        val own = facts ?: return other == null
        return other != null && sameRecording(own, other) != RecordingVerdict.DIFFERENT
    }

    private fun songOf(group: Group): StationSong {
        // A path votes once per song, by its best rank.
        val shares = LinkedHashMap<RadioPath, Double>()
        for (vote in group.votes.sortedByDescending { it.score }) if (vote.path !in shares) shares[vote.path] = vote.score
        // A store lists a song under its plain name; a video title is the last thing to search for.
        val named = group.votes.minBy { it.suggestion.identity.facts?.fromYouTube ?: false }.suggestion
        val identity = named.identity.withFacts(group.facts)
        return StationSong(
            candidate = named.candidate.copy(durationMs = identity.facts?.durationMs, isrc = identity.facts?.isrc),
            identity = identity,
            shares = shares,
            copies = group.votes.mapNotNull { it.suggestion.candidate.track }.distinctBy { it.canonicalId },
        )
    }

    private fun SongIdentity.withFacts(known: RecordingFacts?): SongIdentity =
        if (facts == null || known == null) this
        else SongIdentity(facts.copy(durationMs = known.durationMs, isrc = known.isrc), key, lead, credits)

    private companion object {
        const val ARTIST_REPEAT = 0.5
        const val SHORT_RADIO = 5

        /** Enough to put a like version ahead of a plain song a few ranks above it. */
        const val NIGHTCORE_PREFERENCE = 1.5
    }
}

internal val RadioLane.online: Boolean get() = this != RadioLane.SOUND && this != RadioLane.LIBRARY

private fun laneWeight(lane: RadioLane, anyOnline: Boolean): Double = when (lane) {
    RadioLane.SPOTIFY, RadioLane.YOUTUBE -> 1.0
    // Rarely knows a song, but is the most precise when it does.
    RadioLane.LISTENBRAINZ -> 0.85
    RadioLane.LIBRARY -> 0.8
    RadioLane.SOUND -> if (anyOnline) 0.6 else 1.0
    RadioLane.DEEZER -> 0.55
}

private const val ORIGINALS_AT_LEAST = 0.60
private const val PASSING_AT_MOST = 0.25

/**
 * The factor per seed that keeps a station about what it was started with. [weights] are each
 * seed's lane weights after steering, so skips that sank an original's lanes cannot hand the
 * station to the hearted songs.
 */
internal fun balanceSeeds(roles: List<SeedRole>, weights: List<Double>): List<Double> {
    fun total(role: SeedRole) = roles.indices.filter { roles[it] == role }.sumOf { weights[it] }
    val originals = total(SeedRole.ORIGINAL)
    val liked = total(SeedRole.LIKED)
    val passing = total(SeedRole.PASSING)
    val guests = liked + passing
    if (guests <= 0) return roles.map { 1.0 }
    // No lane knows an original: there is nothing to hold a share, only guests to share out.
    val guestFactor = if (originals <= 0) 1.0 else minOf(1.0, originals * (1 - ORIGINALS_AT_LEAST) / ORIGINALS_AT_LEAST / guests)
    val rest = originals + liked * guestFactor
    val passingFactor = if (passing <= 0 || rest <= 0) guestFactor
    else minOf(guestFactor, rest * PASSING_AT_MOST / (1 - PASSING_AT_MOST) / passing)
    return roles.map {
        when (it) {
            SeedRole.ORIGINAL -> 1.0
            SeedRole.LIKED -> guestFactor
            SeedRole.PASSING -> passingFactor
        }
    }
}
