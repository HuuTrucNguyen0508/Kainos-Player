package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.ProviderRateLimitedException
import com.universalmusic.player.domain.radio.RadioCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

private val SONG = RadioCandidate("Careless Whisper", listOf("George Michael"), 300_000)

private fun mapped(vararg ids: String) = """[{"recording_mbid":null,"artist_name":"George Michael","release_name":"",
    "track_name":"Careless Whisper","spotify_track_ids":[${ids.joinToString(",") { "\"$it\"" }}]}]"""

private fun spotify(id: String, title: String = "Careless Whisper", artist: String = "George Michael", ms: Long = 300_000, playable: Boolean = true) =
    streamedSong(ProviderId.SPOTIFY, id, title, artist, ms, playable = playable)

private class SpotifyRig(scope: TestScope, mapping: String?) {
    val tracks = mutableMapOf<String, () -> Track?>()
    var results: () -> List<Track> = { emptyList() }
    var available = true
    val opened = mutableListOf<String>()
    val queries = mutableListOf<String>()
    val labs = RadioLookupRig(scope) { if (mapping == null) failing(500) else json(mapping) }
    val finder = finder(labs.lookups)

    fun finder(lookups: RadioLookups) = SpotifyTrackFinder(
        lookups = lookups,
        isAvailable = { available },
        getTrack = { id -> opened += id; tracks[id]?.invoke() },
        search = { query -> queries += query; results() },
    )
}

class SpotifyTrackFinderTest {
    @Test
    fun theMappedCopyThatIsTheSameRecordingIsTakenWithoutASearch() = runTest {
        val rig = SpotifyRig(this, mapped("album", "live", "single"))
        rig.tracks["album"] = { spotify("album", ms = 390_000) }
        rig.tracks["live"] = { spotify("live", title = "Careless Whisper - Live") }
        rig.tracks["single"] = { spotify("single") }

        assertEquals("spotify:single", rig.finder.find(SONG)?.canonicalId)

        assertEquals("""[{"artist_name":"George Michael","release_name":"","track_name":"Careless Whisper"}]""", rig.labs.body(0))
        assertEquals(listOf("album", "live", "single"), rig.opened)
        assertTrue(rig.queries.isEmpty())
    }

    @Test
    fun aCopyIsRememberedPlayableAcrossRuns() = runTest {
        val rig = SpotifyRig(this, mapped("single"))
        rig.tracks["single"] = { spotify("single") }
        rig.finder.find(SONG)

        val again = rig.finder(rig.labs.lookups()).find(SONG)

        assertEquals(true, again?.sourceFor(ProviderId.SPOTIFY)?.isPlayable)
        assertEquals(listOf("single"), rig.opened)
    }

    @Test
    fun onlyThreeMappedReleasesAreOpened() = runTest {
        val rig = SpotifyRig(this, mapped("a", "b", "c", "d", "e"))

        assertNull(rig.finder.find(SONG))

        assertEquals(listOf("a", "b", "c"), rig.opened)
    }

    @Test
    fun theSearchIsTheLastResortAndChecksItsAnswersToo() = runTest {
        val rig = SpotifyRig(this, mapped())
        rig.results = {
            listOf(spotify("cover", artist = "Seether"), spotify("gone", playable = false), spotify("single"))
        }

        assertEquals("spotify:single", rig.finder.find(SONG)?.canonicalId)
        assertEquals(listOf("""track:"Careless Whisper" artist:"George Michael""""), rig.queries)

        rig.finder.find(SONG.copy(isrc = "GBBBM8400003"))
        assertEquals("isrc:GBBBM8400003", rig.queries.last())
    }

    @Test
    fun theSearchStillAnswersWhenListenBrainzIsDown() = runTest {
        val rig = SpotifyRig(this, mapping = null)
        rig.results = { listOf(spotify("single")) }

        assertEquals("spotify:single", rig.finder.find(SONG)?.canonicalId)
    }

    @Test
    fun withoutTheMappingAMissedIsrcIsSearchedByNameAndNeverKeptAsAMiss() = runTest {
        val rig = SpotifyRig(this, mapping = null)
        val file = AskedSong.of(localSong(isrc = "GBBBM8400003"))
        assertFailsWith<RadioLookupException> { rig.finder.find(file) }
        assertEquals(listOf("isrc:GBBBM8400003", "track:\"Careless Whisper\" artist:\"George Michael\""), rig.queries)

        rig.results = { listOf(spotify("reissue")) }
        assertEquals("spotify:reissue", rig.finder.find(file)?.canonicalId)
    }

    @Test
    fun anUnreachableListenBrainzLeavesTheSearch() = runTest {
        val rig = SpotifyRig(this, mapped())
        val offline = RadioLookupRig(this) { throw IllegalStateException("connection refused") }
        rig.results = { listOf(spotify("single")) }

        assertEquals("spotify:single", rig.finder(offline.lookups).find(SONG)?.canonicalId)
    }

    @Test
    fun aRateLimitClosesTheSearchForTenMinutes() = runTest {
        val rig = SpotifyRig(this, mapped())
        rig.results = { throw ProviderRateLimitedException("429", 5_000) }

        assertFailsWith<ProviderRateLimitedException> { rig.finder.find(SONG) }
        rig.results = { listOf(spotify("single")) }
        delay(9 * 60_000)
        assertFailsWith<RadioLookupException> { rig.finder.find(SONG) }
        assertEquals(1, rig.queries.size)

        delay(60_000)
        assertEquals("spotify:single", rig.finder.find(SONG)?.canonicalId)
    }

    @Test
    fun aRateLimitWhileOpeningATrackAlsoClosesTheSearch() = runTest {
        val rig = SpotifyRig(this, mapped("single"))
        rig.tracks["single"] = { throw IllegalStateException("wrapped", ProviderRateLimitedException("429", 3_600_000)) }

        assertFailsWith<IllegalStateException> { rig.finder.find(SONG) }
        rig.tracks.clear()
        delay(30 * 60_000)
        assertFailsWith<RadioLookupException> { rig.finder.find(SONG) }

        assertTrue(rig.queries.isEmpty())
    }

    @Test
    fun aMissIsRememberedOnlyWhenSpotifyAnsweredForEveryCopy() = runTest {
        val rig = SpotifyRig(this, mapped("single"))
        rig.tracks["single"] = { error("connection reset") }
        assertFailsWith<IllegalStateException> { rig.finder.find(SONG) }

        rig.tracks.clear()
        assertNull(rig.finder.find(SONG))
        assertNull(rig.finder.find(SONG))

        assertEquals(2, rig.opened.size)
        assertEquals(2, rig.queries.size)
    }

    @Test
    fun nothingIsAskedWhileSpotifyIsUnavailable() = runTest {
        val rig = SpotifyRig(this, mapped("single"))
        rig.available = false

        assertFailsWith<RadioLookupException> { rig.finder.find(SONG) }

        assertTrue(rig.labs.requests.isEmpty() && rig.opened.isEmpty() && rig.queries.isEmpty())
    }
}

class SpotifyRadioSourceTest {
    private class Asked(val seed: String, val exclude: Set<String>, val limit: Int)

    private val asked = mutableListOf<Asked>()
    private var running = 0
    private var mostRunning = 0

    private fun source(rig: SpotifyRig, lookups: RadioLookups = rig.labs.lookups) =
        SpotifyRadioSource(lookups, rig.finder(lookups)) { seed, exclude, limit ->
            asked += Asked(seed.canonicalId, exclude, limit)
            mostRunning = maxOf(mostRunning, ++running)
            delay(500)
            running--
            listOf(spotify("father", title = "Father Figure", ms = 337_000))
        }

    @Test
    fun aSpotifySeedAsksItsOwnRadioForTwelveSongs() = runTest {
        val rig = SpotifyRig(this, mapped())

        val song = source(rig).similarTo(spotify("single")).single()

        assertEquals("Father Figure" to 337_000L, song.title to song.durationMs)
        assertEquals("spotify:father", song.track?.canonicalId)
        assertEquals(setOf("spotify:single"), asked.single().exclude)
        assertEquals(12, asked.single().limit)
        assertTrue(rig.labs.requests.isEmpty())
    }

    @Test
    fun aLocalSeedIsFoundOnSpotifyFirst() = runTest {
        val rig = SpotifyRig(this, mapped("single"))
        rig.tracks["single"] = { spotify("single") }

        assertEquals(1, source(rig).similarTo(localSong()).size)

        assertEquals("spotify:single", asked.single().seed)
    }

    @Test
    fun aSeedSpotifyDoesNotHaveKnowsNothing() = runTest {
        val rig = SpotifyRig(this, mapped())

        assertTrue(source(rig).similarTo(localSong()).isEmpty())

        assertTrue(asked.isEmpty())
    }

    @Test
    fun seedsAreReadOneAtATimeAndKept() = runTest {
        val rig = SpotifyRig(this, mapped())
        val source = source(rig)

        listOf("a", "b", "c").map { async { source.similarTo(spotify(it)) } }.awaitAll()
        source(rig, rig.labs.lookups()).similarTo(spotify("a"))

        assertEquals(1, mostRunning)
        assertEquals(3, asked.size)
    }

    @Test
    fun aRadioThatCannotBeReadIsAFailure() = runTest {
        val rig = SpotifyRig(this, mapped())
        val source = SpotifyRadioSource(rig.labs.lookups, rig.finder) { _, _, _ -> error("no credentials") }

        assertFailsWith<IllegalStateException> { source.similarTo(spotify("single")) }

        assertTrue(rig.labs.cache.stored.isEmpty())
    }
}
