package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.Track
import kotlin.math.abs

/**
 * Finds the same recording listed twice from different sources, such as a local file and the
 * Spotify like of the same song, so lists can show it once.
 *
 * A match needs the same title and the same primary artist after folding case, accents and
 * punctuation, and durations within [DURATION_TOLERANCE_MS] when both are known. Remaster and
 * "official video" style suffixes are ignored; any other suffix ("Live", "Acoustic", "Remix",
 * "Radio Edit") stays part of the title, so a live take never hides the studio one.
 *
 * Only copies from different sources are grouped: two local files, or two Spotify likes, are
 * both shown. The kept copy is local first, then Spotify, then YouTube. Nothing here changes
 * what is stored; it only decides what a list shows and plays.
 */
object DuplicateTracks {
    const val DURATION_TOLERANCE_MS = 3_000L

    /** Where a copy comes from, in keep order: the first kind wins. */
    enum class Origin { LOCAL, SPOTIFY, YOUTUBE }

    /** Null for tracks that can never be matched safely: no title, no artist, or an unknown source. */
    fun key(track: Track): String? {
        val origin = origin(track) ?: return null
        val artist = primaryArtist(track) ?: return null
        val title = titleKey(track.title, artist, origin) ?: return null
        return "$artist\u0000$title"
    }

    /** [key] for a song known only by name, as a suggestion service lists it. */
    internal fun key(title: String, artist: String, fromYouTube: Boolean): String? {
        val lead = artistKey(artist) ?: return null
        val song = titleKey(title, lead, if (fromYouTube) Origin.YOUTUBE else Origin.SPOTIFY) ?: return null
        return "$lead\u0000$song"
    }

    fun origin(track: Track): Origin? {
        val id = track.canonicalId
        return when {
            id.startsWith("local:") || id.startsWith("localfile:") || id.startsWith("localkey:") -> Origin.LOCAL
            id.startsWith("spotify:") -> Origin.SPOTIFY
            id.startsWith("yt:") -> Origin.YOUTUBE
            else -> null
        }
    }

    /** True when [a] and [b] are the same recording from different sources. */
    fun sameRecording(a: Track, b: Track): Boolean {
        val originA = origin(a) ?: return false
        val originB = origin(b) ?: return false
        if (originA == originB) return false
        val keyA = key(a) ?: return false
        return keyA == key(b) && durationsAgree(a.durationMs, b.durationMs)
    }

    /**
     * Groups [tracks] (any order) into kept copies and the copies they hide. Each hidden copy
     * matched its keeper on title, artist and duration, and came from another source.
     */
    fun group(tracks: List<Track>): DuplicateGroups = group(tracks, emptyList())

    /** Fallback copies can join a preferred group or form their own without changing its keeper. */
    internal fun group(tracks: List<Track>, fallback: List<Track>): DuplicateGroups {
        val buckets = LinkedHashMap<String, MutableList<Copy>>()
        fun add(copies: List<Track>, isFallback: Boolean) {
            for (track in copies) {
                val origin = origin(track) ?: continue
                val key = key(track) ?: continue
                buckets.getOrPut(key) { mutableListOf() } += Copy(track, origin, isFallback)
            }
        }
        add(tracks, isFallback = false)
        add(fallback, isFallback = true)

        val keeperOf = HashMap<String, String>()
        for (bucket in buckets.values) {
            if (bucket.size < 2 || bucket.none { it.origin != bucket.first().origin }) continue
            val candidates = bucket.distinctBy { it.track.canonicalId }
            if (candidates.none { it.isFallback }) {
                groupCopies(candidates, keeperOf)
            } else {
                val (preferred, extras) = candidates.partition { !it.isFallback }
                val preferredKeepers = groupCopies(preferred, keeperOf)
                groupCopies(extras, keeperOf, preferredKeepers)
            }
        }
        return DuplicateGroups(keeperOf)
    }

    private data class Copy(val track: Track, val origin: Origin, val isFallback: Boolean)

    private fun groupCopies(
        copies: List<Copy>,
        keeperOf: MutableMap<String, String>,
        preferred: Map<Origin, DurationIndex>? = null,
    ): Map<Origin, DurationIndex> {
        if (copies.isEmpty()) return emptyMap()
        val indexes = Origin.entries.associateWith { DurationIndex() }
        // Three source passes preserve preference without sorting or scanning prior keepers.
        for (origin in Origin.entries) {
            for ((track, source) in copies) {
                if (source != origin) continue
                fun find(index: Map<Origin, DurationIndex>): Track? = Origin.entries.asSequence()
                    .filter { it != origin }
                    .mapNotNull { index[it]?.find(track.durationMs) }
                    .firstOrNull()
                val keeper = preferred?.let(::find) ?: find(indexes)
                if (keeper == null) indexes.getValue(origin).add(track)
                else keeperOf[track.canonicalId] = keeper.canonicalId
            }
        }
        return indexes
    }

    /** Each bucket spans at most the tolerance. Only its extremes can be closest from outside. */
    private class DurationIndex {
        private data class Range(var min: Track, var max: Track)
        private val buckets = HashMap<Long, Range>()
        private var first: Track? = null
        private var unknown: Track? = null

        fun add(track: Track) {
            if (first == null) first = track
            val duration = track.durationMs
            if (duration == null || duration <= 0) {
                if (unknown == null) unknown = track
                return
            }
            val range = buckets.getOrPut(duration / (DURATION_TOLERANCE_MS + 1)) { Range(track, track) }
            if (duration < range.min.durationMs!!) range.min = track
            if (duration > range.max.durationMs!!) range.max = track
        }

        fun find(duration: Long?): Track? {
            if (duration == null || duration <= 0) return first
            unknown?.let { return it }
            val bucket = duration / (DURATION_TOLERANCE_MS + 1)
            for (key in bucket - 1..bucket + 1) {
                val range = buckets[key] ?: continue
                if (durationsAgree(duration, range.min.durationMs)) return range.min
                if (durationsAgree(duration, range.max.durationMs)) return range.max
            }
            return null
        }
    }

    /**
     * True when [upload], a YouTube video from any channel, is titled "Artist - Song" with [seed]'s
     * primary artist and song and runs within [DURATION_TOLERANCE_MS] of it. Lyric and label
     * channels re-upload records under that name, which [sameRecording] misses because the channel
     * is not the artist. Both durations must be known: the title is the only credit.
     */
    fun creditedUpload(seed: Track, upload: Track): Boolean {
        if (origin(upload) != Origin.YOUTUBE) return false
        val seedOrigin = origin(seed)?.takeIf { it != Origin.YOUTUBE } ?: return false
        val seedMs = seed.durationMs ?: return false
        val uploadMs = upload.durationMs ?: return false
        if (seedMs <= 0 || uploadMs <= 0 || abs(seedMs - uploadMs) > DURATION_TOLERANCE_MS) return false
        val artist = primaryArtist(seed) ?: return false
        val parts = upload.title.split(dashSuffix, limit = 2)
        if (parts.size < 2 || artistKey(parts[0]) != artist) return false
        val song = titleKey(parts[1], artist, seedOrigin) ?: return false
        return song == titleKey(seed.title, artist, seedOrigin)
    }

    private fun durationsAgree(a: Long?, b: Long?): Boolean {
        if (a == null || b == null || a <= 0 || b <= 0) return true
        return abs(a - b) <= DURATION_TOLERANCE_MS
    }

    // --- Title -------------------------------------------------------------------------------

    private val bracketed = Regex("""[(\[（【]([^()\[\]（）【】]*)[)\]）】]""")
    /** "Song - Live at Wembley": Spotify and YouTube put version notes after a spaced dash. */
    private val dashSuffix = Regex("""\s+[-–—]\s+""")
    private val featuringWords = Regex("""^(feat|ft|featuring)\b""")
    private val trailingFeaturing = Regex("""(?i)\s+(feat\.?|ft\.|featuring)\s+.*$""")
    private val ignorableNotes = listOf(
        // Remasters are the same recording.
        Regex("""^(\d{4} )?(digital(ly)? )?remaster(ed)?( \d{4})?( version| edition)?$"""),
        Regex("""^remaster(ed)? (in )?\d{4}( version)?$"""),
        Regex("""^explicit( version)?$"""),
        Regex("""^album version$"""),
        // Presentation words on YouTube uploads, not versions.
        Regex("""^official( music| lyric)? (video|audio)$"""),
        Regex("""^(lyric|lyrics) video$"""),
        Regex("""^(lyrics|audio|visuali[sz]er|hd|hq|4k)$"""),
    )

    private fun titleKey(raw: String, artist: String, origin: Origin): String? {
        var title = raw.trim()
        if (origin == Origin.YOUTUBE) title = stripArtistPrefix(title, artist)
        // Notes in brackets: drop featuring credits and ignorable notes, keep the rest.
        val kept = mutableListOf<String>()
        title = bracketed.replace(title) { match ->
            val note = TrackNormalizer.fold(match.groupValues[1])
            if (note.isNotEmpty() && !featuringWords.containsMatchIn(note) && ignorableNotes.none { it.matches(note) }) {
                kept += note
            }
            " "
        }
        // Then dash notes: the first part is the title, each later part a note.
        val parts = title.split(dashSuffix)
        val base = TrackNormalizer.fold(trailingFeaturing.replace(parts.first(), ""))
        parts.drop(1).forEach { part ->
            val note = TrackNormalizer.fold(trailingFeaturing.replace(part, ""))
            if (note.isNotEmpty() && ignorableNotes.none { it.matches(note) }) kept += note
        }
        if (base.isEmpty()) return null
        return (listOf(base) + kept.sorted()).joinToString(" | ")
    }

    /** YouTube titles are often "Artist - Song"; drop the artist so the song alone is compared. */
    private fun stripArtistPrefix(title: String, artist: String): String {
        val parts = title.split(dashSuffix, limit = 2)
        if (parts.size < 2) return title
        return if (artistKey(parts[0]) == artist) parts[1] else title
    }

    // --- Artist ------------------------------------------------------------------------------

    private val artistSeparators = Regex("""\s*(,|;|/|&|\+|\sx\s|\sfeat\.?\s|\sft\.\s|\sfeaturing\s|\svs\.?\s)\s*""", RegexOption.IGNORE_CASE)
    private val youtubeChannelNoise = Regex("""(?i)(\s+-\s+topic|vevo|\s+official)$""")
    private val artistFeaturing = Regex("""(?i)(?:\s*[(\[]\s*|\s+)(?:feat\.?|ft\.?|featuring)\s+.*$""")
    private val unknownArtists = setOf("unknown", "unknown artist", "various artists", "various")

    private fun primaryArtist(track: Track): String? {
        val first = track.artists.firstOrNull()?.name ?: return null
        return artistKey(first)
    }

    /** The lead artist [name] credits as shown, without a YouTube channel suffix or collaborators. */
    fun primaryArtistName(name: String): String? {
        val cleaned = youtubeChannelNoise.replace(name.trim(), "")
        return cleaned.split(artistSeparators).firstOrNull { it.isNotBlank() }?.trim()
    }

    /** Artist credit for display, preserving punctuation in names such as AC/DC. */
    internal fun artistDisplayName(name: String): String =
        youtubeChannelNoise.replace(artistFeaturing.replace(name.trim(), "").trimEnd(), "").trimEnd()

    /** The key two credits share when they name the same lead artist; null for unknown or various artists. */
    fun artistKey(name: String): String? {
        val primary = primaryArtistName(name) ?: return null
        val folded = TrackNormalizer.fold(primary).removePrefix("the ").trim()
        return folded.takeIf { it.isNotEmpty() && it !in unknownArtists }
    }
}

/** Which listed copies a list hides, by canonical id, and the copy each one folds into. */
class DuplicateGroups(private val keeperOf: Map<String, String>) {
    val hiddenCount: Int get() = keeperOf.size

    fun isHidden(canonicalId: String): Boolean = canonicalId in keeperOf

    /** The copy shown in place of [canonicalId]; itself when it is not hidden. */
    fun keeper(canonicalId: String): String = keeperOf[canonicalId] ?: canonicalId

    /** [tracks] without hidden copies, order kept. */
    fun visible(tracks: List<Track>): List<Track> =
        if (keeperOf.isEmpty()) tracks else tracks.filter { it.canonicalId !in keeperOf }

    /** A heart on any copy counts for the copy that is shown. */
    fun effectiveFavorites(favorites: Set<String>): Set<String> {
        if (keeperOf.isEmpty()) return favorites
        val extra = keeperOf.filter { (hidden, _) -> hidden in favorites }.values
        return if (extra.isEmpty()) favorites else favorites + extra
    }

    /** Every copy that folds into [keeperId], including itself: what a heart toggle should cover. */
    fun copiesOf(keeperId: String): Set<String> =
        keeperOf.filterValues { it == keeperId }.keys + keeperId

    override fun equals(other: Any?): Boolean = other is DuplicateGroups && other.keeperOf == keeperOf

    override fun hashCode(): Int = keeperOf.hashCode()

    companion object {
        val NONE = DuplicateGroups(emptyMap())
    }
}
