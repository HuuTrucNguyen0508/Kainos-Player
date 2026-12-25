package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/**
 * Asks the real services about one public song, to notice when one of them changes its answers.
 * Runs only with `KAINOS_RADIO_LIVE=1`. Spotify needs the signed-in receiver, so for it only the
 * ListenBrainz mapping to a Spotify id is real.
 */
class RadioSourcesLiveTest {
    @Test
    fun everyServiceStillKnowsCarelessWhisper() = runBlocking {
        assumeTrue("set KAINOS_RADIO_LIVE=1 to ask the live services", System.getenv("KAINOS_RADIO_LIVE") == "1")
        HttpClient(CIO).use { http ->
            val lookups = RadioLookups(http)
            val seed = localSong(isrc = "GBBBM8400003")
            val song = RadioCandidate(seed.title, listOf("George Michael"), seed.durationMs)

            for (source in listOf(DeezerSource(lookups), ListenBrainzSource(lookups), YouTubeMusicSource(lookups))) {
                val songs = source.similarTo(seed)
                println("LIVE ${source.lane}: ${songs.size} songs: ${songs.take(5).joinToString("; ") { "${it.artists} ${it.title} ${it.durationMs}" }}")
                assertTrue(songs.size >= 20, "${source.lane} gave ${songs.size} songs")
            }
            assertTrue(DeezerSource(lookups).similarTo(localSong()).isNotEmpty(), "Deezer by search")

            // Fewer than 20 similar recordings when this was written, so its artist radio is read too.
            val toppedUp = ListenBrainzSource(lookups).similarTo(localSong("Everything She Wants", "Wham!"))
            println("LIVE topped up: ${toppedUp.size} songs, last ${toppedUp.lastOrNull()?.let { "${it.artists} ${it.title}" }}")
            assertTrue(toppedUp.size >= 20)

            val copy = YouTubeTrackFinder(lookups).find(song)
            println("LIVE YouTube copy: ${copy?.canonicalId} ${copy?.title} ${copy?.durationMs}")
            assertEquals("George Michael", copy?.artists?.first()?.name)

            val mapped = mutableListOf<String>()
            val nowhere: suspend (String) -> Track? = { mapped += it; null }
            SpotifyTrackFinder(lookups, isAvailable = { true }, getTrack = nowhere, search = { emptyList() }).find(song)
            println("LIVE Spotify ids: $mapped")
            assertTrue(mapped.isNotEmpty() && mapped.all { it.length == 22 })
        }
    }
}
