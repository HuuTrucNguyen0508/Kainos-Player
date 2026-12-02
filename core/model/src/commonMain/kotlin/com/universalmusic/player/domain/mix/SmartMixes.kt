package com.universalmusic.player.domain.mix

import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.sqrt

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/** Most mixes Home shows. */
const val MIX_LIMIT = 4

/** Songs a mix aims for. */
const val MIX_TARGET_TRACKS = 30

/** Fewer songs than this is not worth a card. */
const val MIX_MIN_TRACKS = 12

/** A mix of one or two artists is an artist page, not a mix. */
const val MIX_MIN_ARTISTS = 3

/** A song played this recently stays out of every mix. */
const val MIX_REST_MS = 4 * HOUR_MS

/** A favorite unplayed this long comes back as a fresh pick. */
const val MIX_LONG_UNPLAYED_MS = 60 * DAY_MS

/** Silence longer than this ends a listening session. */
const val MIX_SESSION_GAP_MS = 30 * MINUTE_MS

/** Share of a mix drawn from familiar favorites; the rest is less played or long unplayed. */
private const val FAMILIAR_SHARE = 0.6

/** No artist takes more than this share of a mix. */
private const val ARTIST_SHARE = 0.34

private const val CIRCLE_NEIGHBOURS = 5
private const val SEED_CANDIDATES = 16
private const val MIN_EDGE = 0.1

/** Sessions with more artists than this are shuffles of everything and say nothing about taste. */
private const val CROWDED_SESSION = 40

/** Liked Songs read as windows of songs liked around the same time. */
private const val LIKED_WINDOW = 8
private const val LIKED_STEP = 4
private const val LIKED_WEIGHT = 0.5

/** What a mix draws from. Nothing here is fetched: every list is already in the app. */
data class MixLibrary(
    val local: List<Track>,
    /** Kainos hearts on any source, by canonical id. */
    val favorites: Set<String>,
    /** Saved metadata for hearted and played tracks, so a heart resolves to a track. */
    val remembered: List<Track>,
    /** Spotify Liked Songs, newest first. */
    val liked: List<Track>,
    val history: ListenLog,
)

/** Why the artists in a circle belong together. */
enum class MixBond { PLAYED_TOGETHER, LIKED_TOGETHER }

/** What a mix is about, in a form the card can say in a few words. */
sealed interface MixIdentity {
    /** Artists in the mix, the lead first, then the most present. */
    val artists: List<String>

    /** Artists the listener plays in the same sessions, or liked around the same time. */
    data class Circle(override val artists: List<String>, val bond: MixBond) : MixIdentity

    /** Local files that share a genre tag. */
    data class Genre(val genre: String, override val artists: List<String>) : MixIdentity

    /** Hearts and liked songs, for a listener with nothing that groups yet. */
    data class Favorites(override val artists: List<String>) : MixIdentity
}

data class SmartMix(
    /** Stable across rebuilds while the identity holds, so lists can key on it. */
    val id: String,
    val identity: MixIdentity,
    val tracks: List<Track>,
    /** Songs in [tracks] that are less played or long unplayed; the rest are familiar favorites. */
    val freshCount: Int,
    /** The listener's local day these songs were picked for; [id] alone carries over to the next day. */
    val day: Long,
)

/**
 * Up to [MIX_LIMIT] mixes from [library], with no I/O. The same library at the same [nowMs] on the
 * same [day] (the listener's local calendar day) always gives the same mixes; the next day reorders
 * the picks. Every random choice is a hash of the day and the song, so one song more or less moves
 * only that song, and a rebuild after a play does not reshuffle the shelf.
 */
fun buildSmartMixes(library: MixLibrary, nowMs: Long, day: Long): List<SmartMix> =
    MixBuilder(library, nowMs, day).build()

/**
 * Keeps the drawn order but never puts one artist twice in a row. An artist holding more than half
 * of what is left goes next, so every song stays when some order without repeats exists; only
 * songs with nowhere to go are left out.
 */
internal fun <T> spaceByArtist(drawn: List<T>, artistOf: (T) -> Any): List<T> {
    val waiting = drawn.toMutableList()
    val left = drawn.groupingBy(artistOf).eachCount().toMutableMap()
    val out = ArrayList<T>(drawn.size)
    while (waiting.isNotEmpty()) {
        val last = out.lastOrNull()?.let(artistOf)
        val crowding = left.entries.firstOrNull { (artist, count) -> artist != last && 2 * count > waiting.size }?.key
        val index = waiting.indexOfFirst { artistOf(it) != last && (crowding == null || artistOf(it) == crowding) }
        if (index < 0) break
        val next = waiting.removeAt(index)
        left[artistOf(next)] = left.getValue(artistOf(next)) - 1
        out += next
    }
    return out
}

private class Candidate(val track: Track, val artist: Int) {
    /** Same for every copy of one recording, including same-source copies Hide duplicates leaves apart. */
    val recording: String = DuplicateTracks.key(track) ?: track.canonicalId
    var plays = 0
    var skips = 0
    var lastPlayedAtMs: Long? = null
    var hearted = false
    var liked = false
}

private class Edge {
    var played = 0.0
    var liked = 0.0
    val total: Double get() = played + liked
}

private class MixBuilder(private val library: MixLibrary, private val nowMs: Long, private val day: Long) {
    private val byId = LinkedHashMap<String, Track>()
    private val localIds = library.local.mapTo(HashSet()) { it.canonicalId }
    private val artistIndex = LinkedHashMap<String, Int>()
    private val artistKeys = ArrayList<String>()
    private val artistNames = ArrayList<String>()
    private val candidates = LinkedHashMap<String, Candidate>()
    private val edges = HashMap<Long, Edge>()
    private val usedArtists = HashSet<Int>()
    /** Recordings already in an earlier mix. */
    private val usedRecordings = HashSet<String>()
    /** Recordings with any copy heard in the last [MIX_REST_MS]; filled once history is read. */
    private val restingRecordings = HashSet<String>()

    private val copies = run {
        // Liked Songs before hearts: a heart keeps the track as it was, Liked says whether it plays today.
        (library.local + library.liked + library.remembered).forEach {
            byId.putIfAbsent(it.canonicalId, it)
        }
        val historyOnly = library.history.tracks.filter { byId.putIfAbsent(it.canonicalId, it) == null }
        // Only copies that play here group: a deleted file or a greyed-out Spotify like must not hide one that does.
        fun live(tracks: List<Track>) = tracks.map { byId.getValue(it.canonicalId) }.filter {
            it.playableSources().isNotEmpty() && (DuplicateTracks.origin(it) != DuplicateTracks.Origin.LOCAL || it.canonicalId in localIds)
        }
        val libraryCopies = live(library.local + library.remembered + library.liked)
        // History can supply a recording or add plays to a Library keeper.
        DuplicateTracks.group(libraryCopies, live(historyOnly))
    }

    fun build(): List<SmartMix> {
        library.local.forEach { candidateFor(it.canonicalId) }
        library.favorites.sorted().forEach { candidateFor(it)?.hearted = true }
        library.liked.forEach { candidateFor(it.canonicalId)?.liked = true }
        readHistory()
        readLikedWindows()
        candidates.values.filter { candidate -> candidate.lastPlayedAtMs?.let { nowMs - it < MIX_REST_MS } == true }
            .mapTo(restingRecordings) { it.recording }

        val byArtist = candidates.values.groupBy { it.artist }
        val circles = circleSeeds(byArtist).iterator()
        val mixes = mutableListOf<SmartMix>()
        fun addCircles(until: Int) {
            while (mixes.size < until && circles.hasNext()) circle(circles.next(), byArtist)?.let(mixes::add)
        }
        // One slot is left for a genre so a library with tags shows both kinds; circles fill it otherwise.
        addCircles(MIX_LIMIT - 1)
        for (genre in genres()) {
            if (mixes.size >= MIX_LIMIT) break
            genreMix(genre)?.let(mixes::add)
        }
        addCircles(MIX_LIMIT)
        if (mixes.isEmpty()) favoritesMix()?.let(mixes::add)
        return mixes
    }

    // --- Pool -------------------------------------------------------------------------------

    /** The kept copy of [id], when it can play here and names an artist. */
    private fun candidateFor(id: String): Candidate? {
        val keeperId = copies.keeper(id)
        candidates[keeperId]?.let { return it }
        val track = byId[keeperId] ?: return null
        // A local file outside the current scan is gone or out of the chosen folders.
        if (DuplicateTracks.origin(track) == DuplicateTracks.Origin.LOCAL && keeperId !in localIds) return null
        if (track.playableSources().isEmpty()) return null
        val artist = artistOf(track) ?: return null
        return Candidate(track, artist).also { candidates[keeperId] = it }
    }

    /** The track's lead artist as Hide duplicates keys it, so a YouTube channel is its artist. */
    private fun artistOf(track: Track): Int? {
        val name = track.artists.firstOrNull()?.name ?: return null
        val key = DuplicateTracks.artistKey(name) ?: return null
        val displayName = DuplicateTracks.artistDisplayName(name)
        val index = artistIndex.getOrPut(key) {
            artistKeys += key
            artistNames += displayName
            artistNames.lastIndex
        }
        if (displayName.length < artistNames[index].length) artistNames[index] = displayName
        return index
    }

    private fun readHistory() {
        var sessionArtists = LinkedHashSet<Int>()
        var sessionEnd: Long? = null
        for (listen in library.history.listens) {
            if (sessionEnd != null && listen.startedAtMs - sessionEnd > MIX_SESSION_GAP_MS) {
                linkSession(sessionArtists)
                sessionArtists = LinkedHashSet()
            }
            sessionEnd = maxOf(sessionEnd ?: listen.startedAtMs, listen.startedAtMs + listen.listenedMs)
            val candidate = candidateFor(listen.canonicalId)
            if (candidate != null) {
                if (listen.counted) candidate.plays += 1 else candidate.skips += 1
                candidate.lastPlayedAtMs = maxOf(candidate.lastPlayedAtMs ?: Long.MIN_VALUE, listen.startedAtMs)
            }
            // A song that cannot play here still says which artists go together.
            if (listen.counted) {
                val artist = candidate?.artist ?: byId[copies.keeper(listen.canonicalId)]?.let(::artistOf)
                if (artist != null) sessionArtists += artist
            }
        }
        linkSession(sessionArtists)
    }

    private fun linkSession(artists: Set<Int>) {
        if (artists.size < 2 || artists.size > CROWDED_SESSION) return
        val weight = 1.0 / (artists.size - 1)
        forEachPair(artists.toList()) { edge -> edge.played += weight }
    }

    private fun readLikedWindows() {
        val artists = library.liked.mapNotNull { track -> candidates[copies.keeper(track.canonicalId)]?.artist }
        if (artists.size < 2) return
        var start = 0
        while (start < artists.size - 1) {
            val window = artists.subList(start, minOf(start + LIKED_WINDOW, artists.size)).distinct()
            if (window.size >= 2) {
                val weight = LIKED_WEIGHT / (window.size - 1)
                forEachPair(window) { edge -> edge.liked += weight }
            }
            start += LIKED_STEP
        }
    }

    private inline fun forEachPair(artists: List<Int>, add: (Edge) -> Unit) {
        for (i in artists.indices) for (j in i + 1 until artists.size) {
            add(edges.getOrPut(pairKey(artists[i], artists[j])) { Edge() })
        }
    }

    private fun pairKey(a: Int, b: Int): Long =
        if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()

    // --- Circles ----------------------------------------------------------------------------

    private val neighbours: Map<Int, List<Pair<Int, Edge>>> by lazy {
        val out = HashMap<Int, MutableList<Pair<Int, Edge>>>()
        edges.forEach { (key, edge) ->
            val a = (key ushr 32).toInt()
            val b = key.toInt()
            out.getOrPut(a) { mutableListOf() } += b to edge
            out.getOrPut(b) { mutableListOf() } += a to edge
        }
        out
    }

    private val strength: Map<Int, Double> by lazy {
        neighbours.mapValues { (_, list) -> list.sumOf { it.second.total } }
    }

    /** The artists most worth building around today: the strongest, reordered by the day. */
    private fun circleSeeds(byArtist: Map<Int, List<Candidate>>): List<Int> =
        byArtist.keys
            .filter { neighbours.containsKey(it) }
            .map { it to affinity(byArtist.getValue(it)) }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { artistKeys[it.first] })
            .take(SEED_CANDIDATES)
            .sortedByDescending { (artist, score) -> score * (0.35 + unit("seed", artistKeys[artist])) }
            .map { it.first }

    private fun affinity(tracks: List<Candidate>): Double =
        tracks.sumOf { 1.0 + 2 * minOf(it.plays, 20) + (if (it.hearted) 3 else 0) + (if (it.liked) 1 else 0) }

    private fun circle(seed: Int, byArtist: Map<Int, List<Candidate>>): SmartMix? {
        if (seed in usedArtists) return null
        val seedStrength = strength[seed] ?: return null
        val chosen = neighbours.getValue(seed)
            .filter { (artist, edge) -> artist !in usedArtists && edge.total >= MIN_EDGE && byArtist.containsKey(artist) }
            // Cosine, so an artist who goes with everything does not crowd out the close ones.
            .sortedWith(
                compareByDescending<Pair<Int, Edge>> { (artist, edge) -> edge.total / sqrt(seedStrength * strength.getValue(artist)) }
                    .thenBy { artistKeys[it.first] },
            )
            .take(CIRCLE_NEIGHBOURS)
        if (chosen.size < MIX_MIN_ARTISTS - 1) return null
        val circle = listOf(seed) + chosen.map { it.first }
        val members = circle.flatMap { byArtist.getValue(it) }
        val id = "circle:${artistKeys[seed]}"
        // The card is named for the seed, so a seed whose songs all rest today makes no circle.
        val picked = pick(members, id)?.takeIf { picked -> picked.tracks.any { it.artist == seed } } ?: return null
        usedArtists += circle
        val bond = if (chosen.sumOf { it.second.played } >= chosen.sumOf { it.second.liked }) MixBond.PLAYED_TOGETHER else MixBond.LIKED_TOGETHER
        return picked.toMix(id, lead = seed) { artists -> MixIdentity.Circle(artists, bond) }
    }

    // --- Genres -----------------------------------------------------------------------------

    private class GenreGroup(val key: String, val name: String, val members: MutableList<Candidate> = mutableListOf())

    /**
     * Local genre tags, most-filled first with the day's reordering, each split on ; / and commas.
     * Streamed songs carry no tags, so an untagged song takes its artist's most used local tag.
     */
    private fun genres(): List<GenreGroup> {
        val tagsOf = candidates.values.associateWith { genreTags(it.track.genre) }
        val groups = LinkedHashMap<String, GenreGroup>()
        for ((candidate, tags) in tagsOf) {
            tags.forEach { (name, key) -> groups.getOrPut(key) { GenreGroup(key, name) }.members += candidate }
        }
        // Each artist's most used tag however it is spelled; a tie goes to the first key in alphabetical order.
        val artistTag = tagsOf.entries
            .flatMap { (candidate, tags) -> tags.map { (_, key) -> candidate.artist to key } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, keys) -> keys.sorted().groupingBy { it }.eachCount().maxBy { it.value }.key }
        for ((candidate, tags) in tagsOf) {
            if (tags.isEmpty()) artistTag[candidate.artist]?.let { groups.getValue(it).members += candidate }
        }
        return groups.values
            .filter { group -> group.members.distinctBy { it.artist }.size >= MIX_MIN_ARTISTS }
            .sortedWith(
                compareByDescending<GenreGroup> { it.members.size * (0.35 + unit("genre", it.key)) }.thenBy { it.key },
            )
    }

    /** A tag split into its genres as (shown name, folded key), leaving out years and vague words. */
    private fun genreTags(tag: String?): List<Pair<String, String>> =
        tag.orEmpty().split(';', '/', ',')
            .map { it.trim() to TrackNormalizer.fold(it) }
            .filter { (_, key) -> key.length >= 2 && !key.all { it.isDigit() || it == ' ' } && key !in vagueGenres }
            .distinctBy { it.second }

    private fun genreMix(genre: GenreGroup): SmartMix? {
        val id = "genre:${genre.key}"
        val picked = pick(genre.members, id) ?: return null
        return picked.toMix(id, lead = null) { artists -> MixIdentity.Genre(genre.name, artists) }
    }

    private fun favoritesMix(): SmartMix? {
        val id = "favorites"
        val picked = pick(candidates.values.filter { it.hearted || it.liked }, id) ?: return null
        return picked.toMix(id, lead = null) { artists -> MixIdentity.Favorites(artists) }
    }

    // --- Picking ----------------------------------------------------------------------------

    private class Picked(val tracks: List<Candidate>, val fresh: Set<Candidate>)

    private fun Candidate.longUnplayed(): Boolean = lastPlayedAtMs?.let { nowMs - it >= MIX_LONG_UNPLAYED_MS } ?: false

    private fun Candidate.familiar(): Boolean = (hearted || plays >= 2) && !longUnplayed()

    /**
     * About [FAMILIAR_SHARE] familiar favorites, the rest less played or long unplayed, each side
     * drawn by weight in the day's order, each recording once. A recording with any copy heard in
     * the last [MIX_REST_MS] and songs mostly skipped stay out, no artist passes [ARTIST_SHARE],
     * and no artist plays twice in a row.
     */
    private fun pick(members: List<Candidate>, salt: String): Picked? {
        val eligible = members.filter { candidate ->
            candidate.recording !in usedRecordings &&
                candidate.recording !in restingRecordings &&
                !(candidate.skips >= 3 && candidate.skips > candidate.plays)
        }
        val recordings = eligible.mapTo(HashSet()) { it.recording }.size
        if (recordings < MIX_MIN_TRACKS) return null
        val (familiar, fresh) = eligible.partition { it.familiar() }
        val familiarQueue = ArrayDeque(familiar.sortedByDescending { draw(salt, it, 1.0 + minOf(it.plays, 20) + (if (it.hearted) 3 else 0) + (if (it.liked) 1 else 0)) })
        val freshQueue = ArrayDeque(fresh.sortedByDescending { draw(salt, it, 1.0 + (if (it.hearted || it.liked) 2 else 0) + (if (it.longUnplayed()) 2 else 0)) })
        val target = minOf(MIX_TARGET_TRACKS, recordings)
        val cap = maxOf(2, ceil(target * ARTIST_SHARE).toInt())
        val perArtist = HashMap<Int, Int>()
        val drawnRecordings = HashSet<String>()
        val drawn = mutableListOf<Candidate>()
        var familiarTaken = 0
        while (drawn.size < target && (familiarQueue.isNotEmpty() || freshQueue.isNotEmpty())) {
            // Keep the running share near FAMILIAR_SHARE: familiar while behind it, fresh while ahead.
            val wantFamiliar = familiarTaken < FAMILIAR_SHARE * (drawn.size + 1)
            val queue = when {
                wantFamiliar && familiarQueue.isNotEmpty() -> familiarQueue
                freshQueue.isNotEmpty() -> freshQueue
                else -> familiarQueue
            }
            val next = queue.removeFirst()
            if ((perArtist[next.artist] ?: 0) >= cap || next.recording in drawnRecordings) continue
            drawnRecordings += next.recording
            perArtist[next.artist] = (perArtist[next.artist] ?: 0) + 1
            if (queue === familiarQueue) familiarTaken += 1
            drawn += next
        }
        val spaced = spaceByArtist(drawn) { it.artist }
        if (spaced.size < MIX_MIN_TRACKS || spaced.distinctBy { it.artist }.size < MIX_MIN_ARTISTS) return null
        return Picked(spaced, spaced.filterTo(HashSet()) { !it.familiar() })
    }

    /** Makes the card and takes its songs out of the mixes still to come. */
    private fun Picked.toMix(id: String, lead: Int?, identity: (List<String>) -> MixIdentity): SmartMix {
        usedRecordings += tracks.map { it.recording }
        val counts = tracks.groupingBy { it.artist }.eachCount()
        val artists = counts.keys
            .sortedWith(compareByDescending<Int> { it == lead }.thenByDescending { counts.getValue(it) }.thenBy { artistNames[it] })
            .map { artistNames[it] }
        return SmartMix(id, identity(artists), tracks.map { it.track }, freshCount = fresh.size, day = day)
    }

    /** Efraimidis–Spirakis key: sorting by it descending is a weighted draw without replacement. */
    private fun draw(salt: String, candidate: Candidate, weight: Double): Double =
        ln(unit(salt, candidate.track.canonicalId)) / weight

    /** A number in (0, 1) fixed by the day, [salt] and [key]. */
    private fun unit(salt: String, key: String): Double {
        var hash = -0x340d631b7bdddcdbL xor day * -0x61c8864680b583ebL
        for (text in arrayOf(salt, key)) {
            for (char in text) {
                hash = (hash xor char.code.toLong()) * 0x100000001b3L
            }
            hash = (hash xor 0xff) * 0x100000001b3L
        }
        // Finalise so neighbouring days and keys spread across the whole range.
        hash = (hash xor (hash ushr 33)) * -0xae502812aa7333L
        hash = (hash xor (hash ushr 33)) * -0x3b314601e57a13adL
        hash = hash xor (hash ushr 33)
        return ((hash ushr 11) + 1).toDouble() / ((1L shl 53) + 1).toDouble()
    }

    private companion object {
        val vagueGenres = setOf("other", "unknown", "misc", "miscellaneous", "genre", "none")
    }
}
