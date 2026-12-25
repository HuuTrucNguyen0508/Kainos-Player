package com.universalmusic.player.domain.radio.source

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private const val SEARCH = """[
    {"recording_name":"Careless Whisper","recording_mbid":"studio-1","release_name":"Make It Big","artist_credit_name":"George Michael","artist_credit_id":142},
    {"recording_name":"George Michael – Careless Whisper RMX","recording_mbid":"remix","artist_credit_name":"Genreal Mymbloe"},
    {"recording_name":"Careless Whisper (George Michael cover)","recording_mbid":"cover","artist_credit_name":"Heretic"},
    {"recording_name":"Careless Whisper (live)","recording_mbid":"live","artist_credit_name":"George Michael"},
    {"recording_name":"Careless Whisper","recording_mbid":"studio-2","artist_credit_name":"George Michael"},
    {"recording_name":"Careless Whisper","recording_mbid":null,"artist_credit_name":"George Michael"}]"""

private const val LOOKUP_SEED = """[{"artist_credit_name":"George Michael","recording_name":"Careless Whisper",
    "artist_credit_mbids":["artist-gm"],"recording_mbid":"studio-1","length":391666,"original_recording_mbid":"studio-1"}]"""

private const val ARTIST_RADIO = """{
    "artist-prince":[{"recording_mbid":"kiss","similar_artist_name":"Prince","total_listen_count":4},
                     {"recording_mbid":"rain","similar_artist_name":"Prince","total_listen_count":9}],
    "artist-sade":[{"recording_mbid":"smooth-old","similar_artist_name":"Sade","total_listen_count":12}]}"""

private const val LOOKUP_NAMES = """[
    {"recording_mbid":"rain","original_recording_mbid":"rain","recording_name":"Purple Rain","artist_credit_name":"Prince","length":520000},
    {"recording_mbid":"smooth","original_recording_mbid":"smooth-old","recording_name":"Smooth Operator","artist_credit_name":"Sade","length":0},
    {"recording_mbid":null,"original_recording_mbid":"kiss","recording_name":null,"artist_credit_name":null}]"""

private fun similar(count: Int) = (1..count).joinToString(",", "[", "]") {
    """{"recording_mbid":"n$it","recording_name":"Song $it","artist_credit_name":"Artist $it","artist_credit_mbids":null,"score":${it * 2}}"""
}

class ListenBrainzSourceTest {
    private var similarAnswer = similar(2)
    private val answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { request ->
        json(when (request.url.encodedPath) {
            "/recording-search/json" -> SEARCH
            "/similar-recordings/json" -> similarAnswer
            "/recording-mbid-lookup/json" ->
                if ("studio-1" in (request.body as io.ktor.http.content.TextContent).text) LOOKUP_SEED else LOOKUP_NAMES
            "/1/lb-radio/artist/artist-gm" -> ARTIST_RADIO
            else -> error("unexpected ${request.url}")
        })
    }

    @Test
    fun theWholeClusterOfTheRecordingIsAskedAtOnce() = runTest {
        similarAnswer = similar(25)
        val rig = RadioLookupRig(this, answer)

        val songs = ListenBrainzSource(rig.lookups).similarTo(localSong())

        assertEquals(listOf("/recording-search/json", "/similar-recordings/json"), rig.paths)
        assertEquals(
            """[{"recording_mbids":["studio-1","studio-2"],"algorithm":"session_based_days_7500_session_300_contribution_5_threshold_15_limit_50_skip_30"}]""",
            rig.body(1),
        )
        assertEquals(25, songs.size)
        assertEquals("Song 25", songs.first().title, "highest score first")
    }

    @Test
    fun tooFewNeighboursAreToppedUpWithTheArtistsRadio() = runTest {
        val rig = RadioLookupRig(this, answer)

        val songs = ListenBrainzSource(rig.lookups).similarTo(localSong())

        assertEquals(listOf("Song 2", "Song 1", "Smooth Operator", "Purple Rain"), songs.map { it.title })
        assertEquals(listOf(null, 520_000L), songs.takeLast(2).map { it.durationMs })
        val radio = rig.requests[3].url
        assertEquals("api.listenbrainz.org", radio.host)
        assertEquals(
            listOf("easy", "10", "5", "0", "100"),
            listOf("mode", "max_similar_artists", "max_recordings_per_artist", "pop_begin", "pop_end").map { radio.parameters[it] },
        )
        assertEquals("""[{"recording_mbid":"smooth-old"},{"recording_mbid":"rain"},{"recording_mbid":"kiss"}]""", rig.body(4))
    }

    @Test
    fun aFailingTopUpKeepsTheNeighboursAlreadyFound() = runTest {
        val rig = RadioLookupRig(this) { if ("lb-radio" in it.url.encodedPath) failing(500) else answer(it) }

        assertEquals(2, ListenBrainzSource(rig.lookups).similarTo(localSong()).size)
    }

    @Test
    fun aFailingTopUpWithNothingElseIsAFailure() = runTest {
        similarAnswer = "[]"
        val rig = RadioLookupRig(this) { if ("lb-radio" in it.url.encodedPath) failing(500) else answer(it) }

        assertFailsWith<RadioLookupException> { ListenBrainzSource(rig.lookups).similarTo(localSong()) }
    }

    @Test
    fun aSearchThatOnlyFindsRemixesAndCoversKnowsNothing() = runTest {
        val rig = RadioLookupRig(this, answer)

        assertTrue(ListenBrainzSource(rig.lookups).similarTo(localSong(artist = "Wham!")).isEmpty())

        assertEquals(1, rig.requests.size)
    }

    @Test
    fun aSeedWithoutAnArtistIsNeverSearchedEvenWithAnIsrc() = runTest {
        val rig = RadioLookupRig(this, answer)

        assertTrue(ListenBrainzSource(rig.lookups).similarTo(localSong(artist = null, isrc = "GBBBM8400003")).isEmpty())

        assertTrue(rig.requests.isEmpty())
    }

    @Test
    fun anErrorObjectInPlaceOfTheListIsAFailure() = runTest {
        val rig = RadioLookupRig(this) { json("""{"error":"the index is being rebuilt"}""") }

        assertFailsWith<RadioLookupException> { ListenBrainzSource(rig.lookups).similarTo(localSong()) }

        assertTrue(rig.cache.stored.isEmpty())
    }

    @Test
    fun aLaterRunAnswersFromWhatWasKept() = runTest {
        val rig = RadioLookupRig(this, answer)
        val first = ListenBrainzSource(rig.lookups).similarTo(localSong())
        val asked = rig.requests.size

        assertEquals(first, ListenBrainzSource(rig.lookups()).similarTo(localSong()))
        assertEquals(asked, rig.requests.size)
    }
}
