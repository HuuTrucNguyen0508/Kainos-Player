package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.Track

/** Only explicit differences in the recording can overrule an equal ISRC. */
internal object RecordingVersions {
    private val bracketed = Regex("""[(\[（【]([^()\[\]（）【】]*)[)\]）】]""")
    private val separator = Regex("""\s+[-–—]\s+|\||//""")
    private val featuring = Regex("""\b(feat|ft|featuring)\b.*$""")
    private val nightcore = Regex("""\bnight ?core\b""")
    private val spedUp = Regex("""\bsped ?up\b""")
    private val slowed = Regex("""\bslowed\b""")
    private val noteWords = Regex("""\b(live|acoustic|remix|rmx|cover|instrumental|karaoke)\b""")

    fun conflict(a: Track, b: Track): Boolean = conflict(
        RecordingFacts(a.title, a.artists.firstOrNull()?.name.orEmpty()),
        RecordingFacts(b.title, b.artists.firstOrNull()?.name.orEmpty()),
    )

    fun conflict(a: RecordingFacts, b: RecordingFacts): Boolean {
        // An ISRC-only lookup has no version evidence either way.
        if (a.title.isBlank() || b.title.isBlank()) return false
        return versions(a) != versions(b)
    }

    private fun versions(facts: RecordingFacts): Set<String> = buildSet {
        val artist = DuplicateTracks.primaryArtistName(facts.artist).orEmpty()
        if (nightcore.containsMatchIn(TrackNormalizer.fold(artist))) add("nightcore")

        fun read(text: String, isNote: Boolean) {
            val words = featuring.replace(TrackNormalizer.fold(text), "").trim()
            if (nightcore.containsMatchIn(words)) add("nightcore")
            if (spedUp.containsMatchIn(words)) add("sped up")
            if (slowed.containsMatchIn(words)) add("slowed")
            if (isNote) {
                for (match in noteWords.findAll(words)) {
                    add(if (match.value == "rmx") "remix" else match.value)
                }
            }
        }

        // "Live Forever" is a title, including in "Oasis - Live Forever".
        val plain = bracketed.replace(facts.title) {
            read(it.groupValues[1], isNote = true)
            " "
        }
        val parts = plain.split(separator)
        val hasCredit = parts.size > 1 && artist.isNotEmpty() &&
            DuplicateTracks.artistKey(parts.first()) == DuplicateTracks.artistKey(artist)
        val titleIndex = if (hasCredit) 1 else 0
        parts.forEachIndexed { index, part -> read(part, isNote = index > titleIndex) }
    }
}
