package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track

/**
 * Song identities by canonical id. Working out a whole library takes a noticeable moment and the
 * library barely changes, so every station shares [Shared].
 */
internal open class SongIdentities {
    object Shared : SongIdentities()

    private class Entry(val track: Track, val identity: SongIdentity)
    private val entries = HashMap<String, Entry>()

    fun of(track: Track): SongIdentity = synchronized(entries) {
        entries[track.canonicalId]?.takeIf { it.track sameNameAs track }?.identity
            ?: track.identify().also { 
                // Songs come and go over a long session; starting over once in a while is cheap enough.
                if (entries.size >= MOST_KEPT) entries.clear()
                entries[track.canonicalId] = Entry(track, it)
            }
    }

    private infix fun Track.sameNameAs(other: Track): Boolean = this === other ||
        title == other.title && durationMs == other.durationMs && isrc == other.isrc && artists == other.artists

    private companion object {
        const val MOST_KEPT = 30_000
    }
}

/** One song the listener already has or knows, with what the own-music lanes compare. */
class OwnSong internal constructor(val track: Track, internal val identity: SongIdentity) {
    internal val genres: Set<String> by lazy { genresOf(track.genre) }
    internal val albumArtists: Set<String> by lazy {
        track.album?.artists.orEmpty()
            .mapNotNullTo(hashSetOf()) { DuplicateTracks.artistKey(it.name) }
    }
}

/** The listener's music as one batch sees it: files first, then likes, hearts and played songs. */
class OwnMusic internal constructor(val library: RadioLibrary, private val identities: SongIdentities) {
    val songs: List<OwnSong> = buildList(library.local.size + library.known.size) {
        val seen = HashSet<String>()
        for (list in listOf(library.local, library.known)) {
            for (track in list) if (seen.add(track.canonicalId)) add(OwnSong(track, identities.of(track)))
        }
    }

    private val byId = songs.associateBy { it.track.canonicalId }
    private val byKey = songs.groupBy { it.identity.key }
    private val byIsrc = songs.filter { it.identity.facts?.isrc != null }.groupBy { isrcKey(it.identity.facts?.isrc) }

    internal val soundSpace: SoundSpace by lazy { SoundSpace.of(library) }

    /** How rare a genre is among the songs that name one: sharing "Pop" says less than sharing "Trance". */
    internal val genreRarity: Map<String, Double> by lazy {
        val named = songs.filter { it.genres.isNotEmpty() }
        val counts = HashMap<String, Int>()
        named.forEach { song -> song.genres.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        counts.mapValues { 1.0 - it.value.toDouble() / named.size }
    }

    operator fun contains(canonicalId: String): Boolean = canonicalId in byId || canonicalId in library.favorites

    /** True when the listener knows a song by this name, in whatever length. */
    internal fun knowsTitle(key: String): Boolean = key in byKey

    /** The listener's songs that are, or may be, the recording [identity] names. */
    internal fun matches(identity: SongIdentity): List<OwnSong> {
        val facts = identity.facts ?: return byKey[identity.key].orEmpty()
        val sameCode = isrcKey(facts.isrc)?.let(byIsrc::get).orEmpty()
        return (byKey[identity.key].orEmpty() + sameCode).distinct().filter { song ->
            song.identity.facts?.let { sameRecording(facts, it) != RecordingVerdict.DIFFERENT } ?: false
        }
    }

    /** [seed] itself in the library when it is there, else its copies: the source of genre and sound. */
    internal fun copiesOf(seed: Track): List<OwnSong> =
        (listOfNotNull(byId[seed.canonicalId]) + matches(identities.of(seed))).distinct()

    internal fun featuresOf(seed: Track): TrackFeatures? =
        library.features(seed) ?: copiesOf(seed).firstNotNullOfOrNull { library.features(it.track) }

    internal fun identity(track: Track): SongIdentity = identities.of(track)
}

/**
 * A lane that answers from the listener's own songs. It costs no request, so the station asks it
 * again for every batch instead of keeping an answer that a new file or heart would outdate.
 */
interface OwnMusicSource : RadioSource {
    /** [relatedArtists]: artist names the online lanes returned for [seed], most prominent first. */
    fun similarTo(seed: Track, music: OwnMusic, relatedArtists: List<String> = emptyList()): List<RadioCandidate>
}

/** True when a found copy may stand in for the song [wanted] describes, by the rule of `RecordingMatch`. */
internal fun standsInFor(wanted: RecordingFacts, copy: RecordingFacts): Boolean =
    when (sameRecording(wanted, copy)) {
        RecordingVerdict.SAME -> true
        RecordingVerdict.UNSURE -> (wanted.durationMs ?: 0) <= 0
        RecordingVerdict.DIFFERENT -> false
    }

internal fun isrcKey(isrc: String?): String? = isrc?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.length == 12 }

internal fun OwnSong.asCandidate(): RadioCandidate {
    val named = track.withParsedArtist()
    return RadioCandidate(named.title, named.artists.map { it.name }, track.durationMs, track.isrc, track)
}

private val genreSeparator = Regex("""[/,;|]|\s+(et|and|&)\s+""", RegexOption.IGNORE_CASE)

/** Tags that name no genre at all. */
private val emptyGenres = setOf("", "other", "others", "divers", "autre", "autres", "unknown", "misc", "miscellaneous", "music", "genre")

private fun genresOf(tag: String?): Set<String> =
    tag?.split(genreSeparator)?.map(TrackNormalizer::fold)?.filterNotTo(linkedSetOf()) { it in emptyGenres }.orEmpty()
