package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track

/**
 * Throws out what suggestion services list beside real songs: slowed uploads, loops, hour mixes,
 * karaoke. Words are only trusted where they describe the upload, in a note after the title, so
 * songs called "Loop", "360" or "Best of You" stay.
 */
internal object RadioJunk {
    private const val SHORTEST_MS = 45_000L
    private const val LONGEST_MS = 15 * 60_000L
    private const val LONG_SEED_MS = 12 * 60_000L

    /** How a listing says it differs from the plain song. */
    class Version(val nightcore: Boolean, val spedUp: Boolean, val voiceless: Boolean, val durationMs: Long?) {
        /** Nightcore is sped up by definition, whatever the uploader calls it. */
        val fast: Boolean get() = nightcore || spedUp
    }

    fun version(title: String, artists: List<String>, durationMs: Long?): Version {
        val text = Wording(title, artists)
        return Version(
            nightcore = nightcore.containsMatchIn(text.whole) || text.artists.any(nightcore::containsMatchIn),
            spedUp = spedUp.containsMatchIn(text.whole) && text.whole != "sped up" ||
                text.notes.any(speedNote::matches) || text.artists.any(spedUp::containsMatchIn),
            voiceless = text.notes.any(voiceless::containsMatchIn) || text.artists.any(karaokeArtist::containsMatchIn),
            durationMs = durationMs?.takeIf { it > 0 },
        )
    }

    /** False when a listing with this [version] has no place on a station seeded by [seed]. */
    fun fits(version: Version, seed: Version): Boolean {
        val length = version.durationMs
        return when {
            length != null && length < SHORTEST_MS -> false
            length != null && length > LONGEST_MS && (seed.durationMs ?: 0) <= LONG_SEED_MS -> false
            // The listener loves Nightcore, so only other sped-up uploads need a seed like them.
            version.spedUp && !version.nightcore && !seed.fast -> false
            version.voiceless && !seed.voiceless -> false
            else -> true
        }
    }

    /** True for uploads no station wants, whatever its seed. */
    fun isNeverASong(title: String, artists: List<String>): Boolean {
        val text = Wording(title, artists)
        return text.notes.any { slowedNote.containsMatchIn(it) || spatialNote.matches(it) || loopNote.containsMatchIn(it) || hourNote.matches(it) } ||
            text.brackets.any(loopBracket::matches) ||
            anywhere.any { it.containsMatchIn(text.whole) } ||
            collection.containsMatchIn(text.base) ||
            text.artists.any(spatialArtist::containsMatchIn)
    }

    /** A listing taken apart: folded text, so punctuation and case are gone. */
    private class Wording(title: String, artists: List<String>) {
        val artists = artists.map(TrackNormalizer::fold)
        val brackets = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val base: String
        val whole = TrackNormalizer.fold(title)

        init {
            var rest = title
            while (true) {
                val next = bracketed.replace(rest) { match ->
                    brackets += TrackNormalizer.fold(match.groupValues[1])
                    " "
                }
                if (next == rest) break
                rest = next
            }
            var parts = rest.split(noteSeparator).filter { it.isNotBlank() }
            // "Artist - Song": what follows the artist is the title, not a note.
            val lead = artists.firstOrNull()?.let(DuplicateTracks::artistKey)
            if (parts.size > 1 && lead != null && DuplicateTracks.artistKey(parts[0]) == lead) parts = parts.drop(1)
            base = TrackNormalizer.fold(parts.firstOrNull().orEmpty())
            notes += brackets
            parts.drop(1).mapTo(notes, TrackNormalizer::fold)
        }
    }

    private val bracketed = Regex("""[(\[（【]([^()\[\]（）【】]*)[)\]）】]""")
    private val noteSeparator = Regex("""\s+[-–—|]\s+|\s*(\||//)\s*""")

    // Everything below reads folded text: lower case, no punctuation, single spaces.
    private val nightcore = Regex("""\bnight ?core\b""")
    private val spedUp = Regex("""\bsped ?up\b""")
    private val speedNote = Regex("""(super |ultra )?speed(ed)?( up)?( version| ver| edit| remix)?""")
    private val voiceless = Regex(
        """\b(karaoke|instrumental|inst|off ?vocals?|minus one|backing track|no vocals?|without vocals?|vocals? removed|""" +
            """originally performed by|in the style of|made famous by)\b|カラオケ|オフボーカル|インスト(?!ール)|노래방|伴奏""",
    )
    private val karaokeArtist = Regex("""\bkaraoke\b|\bbacking tracks?\b|カラオケ|노래방""")
    private val slowedNote = Regex("""\b(slowed|daycore|reverb(ed)?)\b""")
    private val spatialNote = Regex("""(8|9|1[0-9]|24|32|48|64|100)d""")
    private val spatialArtist = Regex("""\b\d{1,3}d (tunes|audio|music|sounds?|era)\b""")
    private val loopBracket = Regex("""(\w+ )?loop(ed)?""")
    private val loopNote = Regex("""\bloop(ed)? (version|ver|edit|\d+)\b|\b(seamless|perfect|extended|endless) loop\b|\b(hours?|minutes?|mins?) loop\b|\blooped\b""")
    private val hourNote = Regex("""(one|\d{1,2}) ?(hours?|hrs?|h)( version| ver| loop| mix| extended)?""")
    private val collection = Regex(
        """\bbest of\b.*\b(collection|compilation|playlist|songs|hits|mix)\b|\bcompilation (of|album|mix|vol|\d+)\b""",
    )
    private val anywhere = listOf(
        Regex("""\S .*\b(slowed|daycore)( down)?( (and |n )?reverb(ed)?)?( version| ver)?$"""),
        Regex("""\bslowed (and |n )?reverb(ed)?\b"""),
        Regex("""\b\d{1,3}d (audio|sound|music|surround|version|ver)\b|\b360 (degree |reality )?audio\b"""),
        Regex("""\bbass ?boost(ed)?\b"""),
        Regex("""\b(one|\d{1,2}) ?(hours?|hrs?) (mix|loop|version|ver|extended|playlist|compilation|nonstop)\b"""),
        Regex("""\b(one|\d{1,2}) hours? of\b.*\b(music|mix|songs|piano|sounds)\b"""),
        Regex("""\d+ ?시간|\d+ ?時間|耐久"""),
        Regex("""\b(full|complete) (album|ost|soundtrack|ep)\b|\balbum completo\b"""),
        Regex("""\b(non ?stop|continuous) (dj )?(mix|remix|medley)\b"""),
        Regex("""\bplaylist\b.*\b(mix|songs|music|vol|hour|chill|study|\d{4})\b|\b(mix|songs|music|chill|study|\d{4}) playlist\b"""),
    )
}

private val quoted = Regex("""[「『][^「」『』]*[」』]|[(\[（【][^()\[\]（）【】]*[)\]）】]""")
private val titleParts = Regex("""\s+[-–—|]\s+|\s*(\||//|→)\s*""")
private val uploadWords = Regex("""\b(nightcore|sped ?up|slowed( down)?|reverb(ed)?|official|lyrics?|video|audio|\d+ ?kbps|cc)\b""")

/** The bare name of the song an upload is about: no notes, no version words, no leading artist. */
internal fun bareTitle(title: String, lead: String?): String {
    val open = quoted.replace(title, " ").takeIf { TrackNormalizer.fold(it).isNotEmpty() } ?: title
    val parts = open.split(titleParts)
        .map { uploadWords.replace(TrackNormalizer.fold(it), " ").trim().replace("  ", " ") }
        .filter { it.isNotEmpty() }
    return parts.firstOrNull { it != lead } ?: parts.firstOrNull() ?: TrackNormalizer.fold(title)
}

/** Nightcore and sped-up versions, a style of their own whoever the song is by. */
internal fun isSpedUp(track: Track): Boolean =
    (track.artists.map { it.name } + track.title).any { spedUpStyle.containsMatchIn(TrackNormalizer.fold(it)) }

private val spedUpStyle = Regex("""\b(night ?core|sped ?up)\b""")
