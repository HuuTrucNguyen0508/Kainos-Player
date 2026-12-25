package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate

/**
 * A song as the services are asked about it: by [isrc], by one of its [readings], or, for a file
 * nobody is credited for, by the [words] of its name. A title alone is never asked about, since it
 * finds somebody else's song.
 */
internal class AskedSong private constructor(
    val isrc: String?,
    /** Best first. Each names an artist, so an answer can be checked against it. */
    val readings: List<RecordingFacts>,
    private val durationMs: Long?,
    /** Everybody credited with the song or its album, as artist keys and as separate folded names. */
    private val credits: Set<String> = emptySet(),
    /** Name of an uncredited file without its upload words; null when it is too short to hold an artist as well. */
    val words: String? = null,
) {
    val isAskable: Boolean get() = isrc != null || readings.isNotEmpty() || words != null

    /** The same for two listings that would be asked and checked the same way. */
    val cacheKey: String
        get() = listOf(
            isrc.orEmpty(),
            readings.joinToString(";") { RecordingMatch.key(it).orEmpty().replace(KEY_SEPARATOR, '/') },
            durationMs?.takeIf { it > 0 }?.div(1_000)?.toString().orEmpty(),
        ).joinToString("|") + words?.let { "|$it" }.orEmpty()

    /** What to type into a search box, best first. */
    val searches: List<String> get() = readings.map { it.searchText }.ifEmpty { listOfNotNull(words) }

    /**
     * The listing that is this song: the first that [isSameAs] accepts, else one that is this song
     * for all a radio needs to know, because it runs as long under the same title and
     *  - shares a credit ("Minase" on the file, "Wuthering Waves, Minase" in the store), or
     *  - spells the artist in another script ("Hoshimachi Suisei", "星街すいせい").
     * Only for finding a seed's neighbours: a copy to play must pass [isSameAs].
     */
    fun <T> identify(listings: List<T>, artists: (T) -> List<String>, facts: (T) -> RecordingFacts): T? =
        listings.firstOrNull { isSameAs(facts(it)) }
            ?: listings.firstOrNull { isUnderAnotherCredit(facts(it), artists(it)) }
            ?: listings.firstOrNull { isSpelledOut(facts(it)) }

    private fun isUnderAnotherCredit(listing: RecordingFacts, artists: List<String>): Boolean = readings.any { song ->
        val renamed = listing.copy(artist = song.artist, isrc = null, fromYouTube = song.fromYouTube)
        RecordingMatch.compare(song.copy(isrc = null), renamed) == RecordingVerdict.SAME &&
            (creditsOf(artists).any(credits::contains) || artists.all { it.isLatin() != song.artist.isLatin() })
    }

    /** "Nightcore Dirty Thoughts lyrics Chloe Adams" names a song called Dirty Thoughts by Chloe Adams. */
    private fun isSpelledOut(listing: RecordingFacts): Boolean {
        val name = words?.let { " $it " } ?: return false
        val key = RecordingMatch.key(listing) ?: return false
        val title = key.substringAfter(KEY_SEPARATOR).substringBefore(" | ")
        return " ${key.substringBefore(KEY_SEPARATOR)} " in name && " $title " in name
    }

    /**
     * Whether [listing] is this song. A listing without a length counts only when the song has none
     * either: nothing would tell a studio take from another edition with the same name.
     */
    fun isSameAs(listing: RecordingFacts): Boolean {
        val asked = readings.ifEmpty { listOf(RecordingFacts("", "", durationMs, isrc)) }
        return asked.any { song ->
            when (RecordingMatch.compare(song, listing)) {
                RecordingVerdict.SAME -> true
                RecordingVerdict.UNSURE -> (song.durationMs ?: 0) <= 0
                RecordingVerdict.DIFFERENT -> false
            }
        }
    }

    companion object {
        private const val KEY_SEPARATOR = '\u0000'

        fun of(candidate: RadioCandidate): AskedSong = read(
            title = candidate.title,
            artist = candidate.artists.firstOrNull(),
            durationMs = candidate.durationMs,
            isrc = candidate.isrc,
            fromYouTube = candidate.track?.let(DuplicateTracks::origin) == DuplicateTracks.Origin.YOUTUBE,
        )

        fun of(seed: Track): AskedSong = read(
            title = seed.title,
            artist = seed.artists.firstOrNull()?.name,
            credits = creditsOf((seed.artists + seed.album?.artists.orEmpty()).map { it.name }),
            durationMs = seed.durationMs,
            isrc = seed.isrc,
            fromYouTube = DuplicateTracks.origin(seed) == DuplicateTracks.Origin.YOUTUBE,
        )

        /**
         * A song credited to nobody, or uploaded by a channel that is not the artist, is read from an
         * "Artist - Title" title. The guess is safe because every answer is checked against it.
         */
        private fun read(
            title: String,
            artist: String?,
            durationMs: Long?,
            isrc: String?,
            fromYouTube: Boolean,
            credits: Set<String> = emptySet(),
        ): AskedSong {
            val code = isrc?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.length == ISRC_LENGTH }
            val credited = RecordingFacts(title, artist.orEmpty(), durationMs, code, fromYouTube)
            val parts = title.split(spacedDash, limit = 2)
            val readsAsCredit = parts.size == 2 && (fromYouTube || RecordingMatch.key(credited) == null)
            val fromTitle = if (readsAsCredit) RecordingFacts(parts[1], parts[0], durationMs, code) else null
            val readings = listOfNotNull(credited, fromTitle)
                .filter { RecordingMatch.key(it) != null }
                .distinctBy(RecordingMatch::key)
            return AskedSong(
                isrc = code,
                readings = readings,
                durationMs = durationMs,
                credits = credits,
                words = title.takeIf { readings.isEmpty() }?.let(::spelledOutName),
            )
        }

        private fun spelledOutName(title: String): String? = uploadWords.replace(TrackNormalizer.fold(title), " ")
            .split(' ').filter { it.isNotEmpty() }
            .takeIf { it.size >= NAME_WORDS }?.joinToString(" ")

        private const val ISRC_LENGTH = 12

        /** Fewer words cannot hold both a title and an artist worth trusting. */
        private const val NAME_WORDS = 3
    }
}

/** Words uploads add around a song's name. */
private val uploadWords = Regex("""\b(nightcore|sped up|official|lyrics?|video|audio|mv|hd|hq|4k|\d+ ?kbps)\b""")

private fun String.isLatin(): Boolean = none { it.isLetter() && it.code > LAST_LATIN }

/** Latin letters with every accent end here; Greek, Cyrillic, kana, hanzi and hangul come after. */
private const val LAST_LATIN = 0x24F

private fun creditsOf(names: List<String>): Set<String> = names
    .flatMap { it.split(creditSeparator) + it }.mapNotNullTo(hashSetOf(), DuplicateTracks::artistKey)

private val creditSeparator = Regex("""\s*(,|;|/|、|&)\s*""")

private val spacedDash = Regex("""\s+[-–—]\s+""")
private val bracketed = Regex("""[(\[（【]([^()\[\]（）【】]*)[)\]）】]""")

/** The artist as a search box wants it: a YouTube channel without its " - Topic" or "VEVO". */
internal val RecordingFacts.searchArtist: String
    get() = if (fromYouTube) DuplicateTracks.primaryArtistName(artist) ?: artist else artist.trim()

/**
 * The title as a search box wants it: spelled as listed, but without the notes [RecordingMatch]
 * ignores ("Official Video", "2011 Remaster"), which find nothing. Notes that name another version
 * stay, so a live take is searched as one.
 */
internal val RecordingFacts.searchTitle: String
    get() {
        val wanted = RecordingMatch.key(this)?.substringAfter('\u0000')?.split(" | ").orEmpty().toSet()
        val notes = mutableListOf<String>()
        val bare = bracketed.replace(TrackNormalizer.stripFeaturing(title)) { match ->
            match.groupValues[1].takeIf { TrackNormalizer.fold(it) in wanted }?.let(notes::add)
            " "
        }
        val parts = bare.split(spacedDash).map { it.trim() }.filter { TrackNormalizer.fold(it) in wanted }
        return (parts + notes).joinToString(" ").ifBlank { title.trim() }
    }

internal val RecordingFacts.searchText: String get() = "$searchArtist $searchTitle"
