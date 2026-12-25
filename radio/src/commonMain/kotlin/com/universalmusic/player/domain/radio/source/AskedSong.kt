package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate

/**
 * A song as the services are asked about it: by [isrc], or by one of its [readings]. Without either
 * it is not asked about at all, since a title alone finds somebody else's song.
 */
internal class AskedSong private constructor(
    val isrc: String?,
    /** Best first. Each names an artist, so an answer can be checked against it. */
    val readings: List<RecordingFacts>,
    private val durationMs: Long?,
) {
    val isAskable: Boolean get() = isrc != null || readings.isNotEmpty()

    /** The same for two listings that would be asked and checked the same way. */
    val cacheKey: String
        get() = listOf(
            isrc.orEmpty(),
            readings.joinToString(";") { RecordingMatch.key(it).orEmpty().replace(KEY_SEPARATOR, '/') },
            durationMs?.takeIf { it > 0 }?.div(1_000)?.toString().orEmpty(),
        ).joinToString("|")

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
            durationMs = seed.durationMs,
            isrc = seed.isrc,
            fromYouTube = DuplicateTracks.origin(seed) == DuplicateTracks.Origin.YOUTUBE,
        )

        /**
         * A song credited to nobody, or uploaded by a channel that is not the artist, is read from an
         * "Artist - Title" title. The guess is safe because every answer is checked against it.
         */
        private fun read(title: String, artist: String?, durationMs: Long?, isrc: String?, fromYouTube: Boolean): AskedSong {
            val code = isrc?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.length == ISRC_LENGTH }
            val credited = RecordingFacts(title, artist.orEmpty(), durationMs, code, fromYouTube)
            val parts = title.split(spacedDash, limit = 2)
            val readsAsCredit = parts.size == 2 && (fromYouTube || RecordingMatch.key(credited) == null)
            val fromTitle = if (readsAsCredit) RecordingFacts(parts[1], parts[0], durationMs, code) else null
            return AskedSong(
                isrc = code,
                readings = listOfNotNull(credited, fromTitle)
                    .filter { RecordingMatch.key(it) != null }
                    .distinctBy(RecordingMatch::key),
                durationMs = durationMs,
            )
        }

        private const val ISRC_LENGTH = 12
    }
}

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
