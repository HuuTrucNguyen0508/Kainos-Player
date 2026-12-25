package com.universalmusic.player.domain.matching

import kotlin.test.Test
import kotlin.test.assertEquals

class RecordingMatchTest {
    private val studio = RecordingFacts("Careless Whisper", "George Michael", 300_000)

    @Test
    fun sameTitleArtistAndLengthIsTheSameRecording() =
        verdict(RecordingVerdict.SAME, studio.copy(title = "Careless Whisper (Remastered 2017)", durationMs = 301_500))

    @Test
    fun anotherLengthIsAnotherEdition() = verdict(RecordingVerdict.DIFFERENT, studio.copy(durationMs = 390_000))

    @Test
    fun aMissingLengthLeavesItOpen() = verdict(RecordingVerdict.UNSURE, studio.copy(durationMs = null))

    @Test
    fun versionWordsKeepRecordingsApart() =
        verdict(RecordingVerdict.DIFFERENT, studio.copy(title = "Careless Whisper - Live", durationMs = null))

    @Test
    fun anEqualIsrcOutweighsSpelling() {
        val tagged = studio.copy(isrc = "GBAAA8400001")
        val respelled = RecordingFacts("Careless Whispers", "G. Michael", 305_000, "gb-aaa-84-00001")
        assertEquals(RecordingVerdict.SAME, RecordingMatch.compare(tagged, respelled))
        assertEquals(RecordingVerdict.DIFFERENT, RecordingMatch.compare(tagged, respelled.copy(durationMs = 390_000)))
    }

    @Test
    fun aReissueWithItsOwnIsrcIsStillTheSameRecording() =
        assertEquals(
            RecordingVerdict.SAME,
            RecordingMatch.compare(studio.copy(isrc = "GBAAA8400001"), studio.copy(isrc = "GBAAA1700001")),
        )

    @Test
    fun aYouTubeTitleMayRepeatTheArtist() =
        verdict(
            RecordingVerdict.SAME,
            studio.copy(title = "George Michael - Careless Whisper (Official Video)", fromYouTube = true),
        )

    @Test
    fun fullWidthBracketsAndAlbumVersionNotesCompareLikeTheirPlainForms() {
        verdict(RecordingVerdict.SAME, studio.copy(title = "Careless Whisper（Album Version）"))
        verdict(RecordingVerdict.DIFFERENT, studio.copy(title = "Careless Whisper【Live】"))
    }

    private fun verdict(expected: RecordingVerdict, other: RecordingFacts) {
        assertEquals(expected, RecordingMatch.compare(studio, other))
        assertEquals(expected, RecordingMatch.compare(other, studio))
    }
}
