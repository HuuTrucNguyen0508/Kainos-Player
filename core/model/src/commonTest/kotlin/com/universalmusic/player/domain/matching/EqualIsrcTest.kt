package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.MatchReason
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals

class EqualIsrcTest {
    private val matcher = TrackMatcher()
    private val studio = track("Halo", "Beyoncé", isrc = "USSM10805133", provider = ProviderId.SPOTIFY)

    private fun upload(title: String, artist: String = "Beyonce", album: String? = null) =
        track(title, artist, album, isrc = "ussm10805133", provider = ProviderId.YOUTUBE_MUSIC)

    @Test
    fun explicitVersionsStaySeparateEvenWithCloseOrMissingLengths() {
        val versions = listOf(
            upload("Halo", "Nightcore"),
            upload("Nightcore - Halo"),
            upload("Halo (Nightcore)"),
            upload("Halo - Sped-Up"),
            upload("Halo [Slowed + Reverb]"),
            upload("Halo (DJ Remix)"),
            upload("Halo (Live (2020))"),
            upload("[Intro] - Live", "Unknown Artist"),
            upload("Halo – Live at Wembley"),
            upload("Halo（Acoustic Version）"),
            upload("Halo【Cover】"),
            upload("Halo - Instrumental"),
            upload("Halo (Karaoke)"),
        )
        for (version in versions) {
            for (duration in listOf(241_000L, null)) {
                checkPair(studio, version.copy(durationMs = duration), RecordingVerdict.DIFFERENT, MatchReason.NONE)
            }
        }
        checkPair(upload("Halo (Live)"), upload("Halo (Live Acoustic)"), RecordingVerdict.DIFFERENT, MatchReason.NONE)
    }

    @Test
    fun searchKeepsAnArtistOnlyNightcoreCreditOutOfTheStudioGroup() {
        val fast = upload("Halo", "Nightcore")
        val groups = matcher.group(listOf(studio, fast, upload("Halo (Official Video)")))
        assertEquals(2, groups.size)
        assertEquals(2, groups.first().sources.size)
        assertEquals(fast, groups.last())
    }

    @Test
    fun mergingTwoNightcoreCreditsKeepsTheNextStudioCopySeparate() {
        val groups = matcher.group(listOf(upload("Nightcore - Halo"), upload("Halo", "Nightcore"), studio))
        assertEquals(2, groups.size)
        assertEquals(studio, groups.last())
    }

    @Test
    fun aBareIsrcCannotEraseTheVersionOfASearchGroup() {
        val bare = upload("", "")
        for (fast in listOf(upload("Halo (Nightcore)"), upload("Halo", "Nightcore"))) {
            for (pair in listOf(listOf(fast, bare), listOf(bare, fast))) {
                val groups = matcher.group(pair + studio)
                assertEquals(listOf(fast.title, studio.title), groups.map { it.title })
                assertEquals(fast.artists, groups.first().artists)
            }
        }
    }

    @Test
    fun theSameVersionCanBeNamedInDifferentWays() {
        checkPair(upload("Nightcore - Halo"), upload("Halo", "Nightcore"), RecordingVerdict.SAME, MatchReason.ISRC)
        checkPair(upload("Halo (Sped Up)"), upload("Halo - Sped-Up"), RecordingVerdict.SAME, MatchReason.ISRC)
        checkPair(upload("Halo (DJ Remix)"), upload("Halo - DJ RMX"), RecordingVerdict.SAME, MatchReason.ISRC)
    }

    @Test
    fun theCodeStillCoversSpellingCreditsAndPresentationDifferences() {
        for (copy in listOf(
            upload("Halo (2017 Remaster)", album = "Live Acoustic Remixes"),
            upload("Beyoncé - Halo (Official Video) [Lyrics]"),
            upload("Hàlo (feat. Live)", "B. Knowles"),
        )) {
            checkPair(studio, copy, RecordingVerdict.SAME, MatchReason.ISRC)
        }
        checkPair(upload("Live Forever"), upload("Vivir para siempre"), RecordingVerdict.SAME, MatchReason.ISRC)
        checkPair(upload("Live Forever", "Oasis"), upload("Oasis - Live Forever", "Oasis"), RecordingVerdict.SAME, MatchReason.ISRC)
        checkPair(upload("", ""), upload("Halo (Acoustic)"), RecordingVerdict.SAME, MatchReason.ISRC)
    }

    private fun checkPair(a: Track, b: Track, verdict: RecordingVerdict, reason: MatchReason) {
        for ((left, right) in listOf(a to b, b to a)) {
            val first = requireNotNull(left.recordingFacts())
            val second = requireNotNull(right.recordingFacts())
            val message = "$first / $second"
            assertEquals(verdict, RecordingMatch.compare(first, second), message)
            assertEquals(reason, matcher.match(left, right).reason, message)
        }
    }
}
