package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

private const val NO_DATA = """{"error":{"type":"DataException","message":"no data","code":800}}"""

private fun deezerTrack(title: String, artist: String, artistId: Int, seconds: Int, isrc: String) =
    """{"id":1,"readable":true,"title":"$title","isrc":"$isrc","duration":$seconds,"rank":934777,
        "artist":{"id":$artistId,"name":"$artist","type":"artist"},"album":{"id":2,"title":"x"},"type":"track"}"""

private val STUDIO = deezerTrack("Careless Whisper", "George Michael", 3098, 300, "GBBBM8400003")

/** Shaped as the live search answers: the right name first, but not the right recording. */
private val SEARCH = """{"data":[
    ${deezerTrack("Careless Whisper (Live in Paris, 1988)", "George Michael", 11, 300, "GBARL2502126")},
    ${deezerTrack("Careless Whisper", "Seether", 12, 300, "USWU30900001")},
    ${deezerTrack("Careless Whisper", "George Michael", 13, 390, "GBBBN0009513")},
    $STUDIO],"total":4}"""

private const val RADIO = """{"data":[
    {"id":5,"title":"Fairground","duration":266,"artist":{"id":7,"name":"Simply Red"}},
    {"id":6,"title":"Broken entry","duration":"?","artist":null},
    {"id":8,"title":"Older","duration":332,"artist":{"id":3098,"name":"George Michael"}}]}"""

class DeezerSourceTest {
    @Test
    fun aSeedWithAnIsrcGoesStraightToItsArtistsRadio() = runTest {
        val rig = RadioLookupRig(this) { json(if ("isrc" in it.url.encodedPath) STUDIO else RADIO) }

        val songs = DeezerSource(rig.lookups).similarTo(localSong(isrc = "gb-bbm-84-00003"))

        assertEquals(listOf("/track/isrc:GBBBM8400003", "/artist/3098/radio"), rig.paths)
        assertEquals("40", rig.requests.last().url.parameters["limit"])
        assertEquals(
            listOf(
                RadioCandidate("Fairground", listOf("Simply Red"), 266_000),
                RadioCandidate("Older", listOf("George Michael"), 332_000),
            ),
            songs,
        )
        assertEquals(RadioLane.DEEZER, DeezerSource(rig.lookups).lane)
    }

    @Test
    fun aSearchPassesOverLiveTakesOtherArtistsAndOtherLengths() = runTest {
        val rig = RadioLookupRig(this) { json(if (it.url.encodedPath == "/search") SEARCH else RADIO) }

        DeezerSource(rig.lookups).similarTo(localSong())

        assertEquals("George Michael Careless Whisper", rig.requests.first().url.parameters["q"])
        assertEquals("/artist/3098/radio", rig.paths.last())
    }

    @Test
    fun anIsrcThatNamesAnotherLengthOrNothingFallsBackToTheSearch() = runTest {
        for (byCode in listOf(NO_DATA, deezerTrack("Careless Whisper", "George Michael", 66, 390, "GBBBM8400003"))) {
            val rig = RadioLookupRig(this) {
                json(when (it.url.encodedPath) {
                    "/search" -> SEARCH
                    "/artist/3098/radio" -> RADIO
                    else -> byCode
                })
            }

            assertEquals(2, DeezerSource(rig.lookups).similarTo(localSong(isrc = "GBBBM8400003")).size)
            assertEquals(listOf("/track/isrc:GBBBM8400003", "/search", "/artist/3098/radio"), rig.paths)
        }
    }

    @Test
    fun onlyNearMissesMeansTheSongIsUnknownAndIsNotAskedAgain() = runTest {
        val rig = RadioLookupRig(this) { json(SEARCH) }
        val seed = localSong(title = "Careless Whisper (Acoustic)")

        assertTrue(DeezerSource(rig.lookups).similarTo(seed).isEmpty())
        assertTrue(DeezerSource(rig.lookups()).similarTo(seed).isEmpty())

        assertEquals(listOf("/search"), rig.paths)
    }

    @Test
    fun aSeedWithoutAnArtistOrIsrcIsNotLookedUp() = runTest {
        val rig = RadioLookupRig(this) { json(SEARCH) }

        assertTrue(DeezerSource(rig.lookups).similarTo(localSong(artist = null)).isEmpty())

        assertTrue(rig.requests.isEmpty())
    }

    @Test
    fun theUsedUpQuotaInsideAGoodAnswerIsAFailureAndPausesTheHost() = runTest {
        val rig = RadioLookupRig(this) { json("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""") }
        val source = DeezerSource(rig.lookups)

        assertFailsWith<RadioLookupException> { source.similarTo(localSong()) }
        assertFailsWith<RadioLookupException> { source.similarTo(localSong()) }
        assertEquals(1, rig.requests.size)
        assertTrue(rig.cache.stored.isEmpty())

        delay(5_000)
        assertFailsWith<RadioLookupException> { source.similarTo(localSong()) }
        assertEquals(2, rig.requests.size)
    }

    @Test
    fun aServerErrorIsAFailureNotAnUnknownSong() = runTest {
        val rig = RadioLookupRig(this) { failing(500) }

        assertFailsWith<RadioLookupException> { DeezerSource(rig.lookups).similarTo(localSong()) }

        assertTrue(rig.cache.stored.isEmpty())
    }
}
