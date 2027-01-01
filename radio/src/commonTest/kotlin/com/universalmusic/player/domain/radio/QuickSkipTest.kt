package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.matching.RecordingFacts
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class QuickSkipTest {
    private val studio = suggested("Orbit", "Pilot")
    private val fresh = suggested("Beacon", "Harbor")
    private val skipped = RecordingFacts("Pilot - Orbit", "Pilot", LENGTH, fromYouTube = true)
    private val library = RadioLibrary.EMPTY.copy(
        lastPlayedAtMs = mapOf("yt:original" to NOW),
        quickSkips = listOf(QuickSkip(skipped, NOW)),
    )

    private suspend fun picks(
        candidate: RadioCandidate = studio,
        alternative: RadioCandidate? = fresh,
        familiarity: RadioFamiliarity = RadioFamiliarity.NEW,
        now: Long = NOW + 60_000,
        history: RadioLibrary = library,
        finder: RadioTrackFinder = Shop(),
    ) = radio(
        stationOf(seedSong, dials = RadioDials(familiarity)),
        sources = listOf(Lane(RadioLane.DEEZER) { listOfNotNull(candidate, alternative) }),
        finders = listOf(finder),
        library = history,
        clock = { now },
    ).nextBatch(queueOf(seedSong)).map { it.canonicalId }.toSet()

    @Test
    fun aYouTubeSkipRestsTheSpotifyRecordingOnlyOnNewToMe() = runTest {
        assertEquals(setOf("spotify:Beacon"), picks())
        assertEquals(setOf("spotify:Orbit", "spotify:Beacon"), picks(familiarity = RadioFamiliarity.MIXED))
    }

    @Test
    fun aCachedLibraryStopsRestingTheRecordingAfterFourHours() = runTest {
        val fourHours = 4 * 3_600_000L
        assertEquals(setOf("spotify:Beacon"), picks(now = NOW + fourHours - 1))
        assertEquals(setOf("spotify:Orbit", "spotify:Beacon"), picks(now = NOW + fourHours))
    }

    @Test
    fun evenAMatchingCodeDoesNotRestNightcoreOrARemix() = runTest {
        val code = "GBAAA8400001"
        val history = library.copy(quickSkips = listOf(QuickSkip(skipped.copy(isrc = code), NOW)))
        assertEquals(setOf("spotify:Beacon"), picks(studio.copy(title = "Orbital", isrc = code), history = history))
        for (title in listOf("Orbit (Nightcore)", "Orbit (Club Remix)")) {
            assertEquals(setOf("spotify:$title", "spotify:Beacon"), picks(studio.copy(title = title, isrc = code), history = history))
        }
    }

    @Test
    fun uncertainMatchesStayEligibleUntilACopyConfirmsTheLength() = runTest {
        val unknown = studio.copy(durationMs = null)
        assertEquals(setOf("spotify:Orbit", "spotify:Beacon"), picks(unknown))
        val finder = RadioTrackFinder { song("spotify:" + it.title, it.title, it.artists.first(), LENGTH) }
        assertEquals(setOf("spotify:Beacon"), picks(unknown, finder = finder))
        assertEquals(setOf("spotify:Orbit"), picks(unknown, alternative = null, finder = finder))
    }

    @Test
    fun aFreshThirdSeedBeatsARestingSongEvenWhenLookupConfirmsTheSkip() = runTest {
        val other = song("spotify:second", "Second", "Second Artist")
        val third = song("spotify:third", "Third", "Third Artist")
        for (candidate in listOf(studio, studio.copy(durationMs = null))) {
            val station = radio(
                stationOf(seedSong, other, third, dials = RadioDials(RadioFamiliarity.NEW)),
                sources = listOf(Lane(RadioLane.DEEZER) { listOf(if (it.canonicalId == third.canonicalId) fresh else candidate) }),
                finders = listOf(RadioTrackFinder { song("spotify:" + it.title, it.title, it.artists.first(), LENGTH) }),
                library = library,
            )
            assertEquals(listOf("spotify:Beacon"), station.nextBatch(queueOf(seedSong)).map { it.canonicalId })
        }
    }

    @Test
    fun theOnlyPlayableRecordingCanStillPlay() = runTest {
        assertEquals(setOf("spotify:Orbit"), picks(finder = Shop { it.title == "Orbit" }))
    }
}
