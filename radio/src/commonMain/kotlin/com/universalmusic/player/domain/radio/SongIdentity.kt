package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Track

/**
 * What a station compares songs by, worked out once per song because the text folding behind it is
 * far too slow to repeat for a whole library.
 */
internal class SongIdentity(
    /** Null for a song nobody is credited for; it is then only ever equal to itself. */
    val facts: RecordingFacts?,
    /** [RecordingMatch.key], or the canonical id when the song has no comparable name. */
    val key: String,
    /**
     * Artist key of the lead artist. Null for a file credited to "Nightcore": that names a style, and
     * a station of such files must not space them out like the songs of one singer.
     */
    val lead: String?,
    /** Artist keys of everybody credited, guests included. */
    val credits: Set<String>,
) {
    /** The song under any of its credits, whatever the version: what must not come round again. */
    val families: Set<String> by lazy {
        val family = songFamily(key)
        val title = family.substringAfter(KEY_SEPARATOR)
        if (facts == null) setOf(family) else credits.mapTo(hashSetOf(family)) { "$it$KEY_SEPARATOR$title" }
    }
}

/** [RecordingMatch.compare], which folds both names again each time, skipped where two listings read exactly alike. */
internal fun sameRecording(a: RecordingFacts, b: RecordingFacts): RecordingVerdict =
    if ((a.durationMs ?: 0) > 0 && a == b) RecordingVerdict.SAME else RecordingMatch.compare(a, b)

internal const val KEY_SEPARATOR = '\u0000'
private const val NAMELESS = "id$KEY_SEPARATOR"

private val dash = Regex("""\s+[-–—]\s+""")
private val creditSeparators = Regex("""\s*(,|;|&|\+|\sx\s|\sand\s|\sfeat\.?\s|\sft\.?\s|\sfeaturing\s|\svs\.?\s)\s*""", RegexOption.IGNORE_CASE)
private val guests = Regex("""(?i)\b(?:feat\.?|ft\.?|featuring)\s+([^()\[\]（）]+)""")

/** Version words in a note, which tell two takes of one song apart and not two songs. */
private val versionNote = Regex(
    """\b(live|acoustic|remix|rmx|mix|edit|version|ver|cover|nightcore|sped up|slowed|reverb|instrumental|inst|""" +
        """karaoke|off vocal|remaster|remastered|demo|reprise|extended|piano|orchestral|unplugged|ost|soundtrack|from|""" +
        """lyrics?|video|audio|mv|visuali[sz]er|vip|bootleg|flip|session|english|japanese|korean)\b""",
)

/**
 * A recording key without its version notes, so a live take or a remix counts as the song it is a
 * version of. Notes that are not version words stay: "Game - Opening" and "Game - Ending" differ.
 */
internal fun songFamily(key: String): String {
    val title = key.substringAfter(KEY_SEPARATOR, "")
    val parts = title.split(" | ")
    // "Nightcore - Song": the title is only a label, and the song itself is among the notes.
    if (parts.size < 2 || versionNote.matches(parts.first())) return key
    val kept = parts.filterIndexed { index, part -> index == 0 || !versionNote.containsMatchIn(part) }
    return key.substringBefore(KEY_SEPARATOR) + KEY_SEPARATOR + kept.joinToString(" | ")
}

internal fun identify(
    title: String,
    artists: List<String>,
    durationMs: Long?,
    isrc: String?,
    fromYouTube: Boolean,
    canonicalId: String?,
): SongIdentity? {
    val facts = artists.firstOrNull()?.let { RecordingFacts(title, it, durationMs, isrc, fromYouTube) }
    val key = facts?.let(RecordingMatch::key)
        ?: return canonicalId?.let { SongIdentity(null, NAMELESS + it, null, emptySet()) }
    val credits = linkedSetOf<String>()
    fun credit(name: String) {
        DuplicateTracks.artistKey(name)?.let(credits::add)
    }
    artists.forEach { name ->
        credit(name)
        name.split(creditSeparators).forEach(::credit)
    }
    guests.findAll(title).forEach { match -> match.groupValues[1].split(creditSeparators).forEach(::credit) }
    return SongIdentity(facts, key, DuplicateTracks.artistKey(artists.first())?.takeUnless(versionNote::matches), credits)
}

internal fun Track.identify(): SongIdentity {
    val named = withParsedArtist()
    return requireNotNull(
        identify(
            named.title, named.artists.map { it.name }, named.durationMs, named.isrc,
            fromYouTube = DuplicateTracks.origin(this) == DuplicateTracks.Origin.YOUTUBE, canonicalId = canonicalId,
        ),
    )
}

internal fun RadioCandidate.identify(): SongIdentity? = identify(
    title, artists, durationMs, isrc,
    fromYouTube = track?.let(DuplicateTracks::origin) == DuplicateTracks.Origin.YOUTUBE,
    canonicalId = track?.canonicalId,
)

/**
 * A file without an artist tag is often titled "Artist - Title". Any other nameless title stays
 * nameless: looking it up by title alone would turn the station into a guess.
 */
internal fun Track.withParsedArtist(): Track {
    if (artists.any { it.name.isNotBlank() }) return this
    val parts = title.split(dash, limit = 2)
    if (parts.size < 2 || parts[1].isBlank()) return this
    val lead = DuplicateTracks.artistKey(parts[0]) ?: return this
    // "Nightcore - Song" names the style, not who made it.
    if (versionNote.matches(lead) || TrackNormalizer.fold(parts[1]).isEmpty()) return this
    return copy(title = parts[1].trim(), artists = listOf(ArtistRef("artist:$lead", parts[0].trim())))
}
