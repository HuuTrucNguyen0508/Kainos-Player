package com.universalmusic.player.data.history

import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.platform.localUtcOffsetMs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR
private const val NOW = 20_000 * DAY

internal fun mixFile(artist: String, n: Int) = Track(
    canonicalId = "local:$artist-$n",
    title = "$artist $n",
    artists = listOf(ArtistRef("artist:$artist", artist)),
    durationMs = 200_000,
    sources = listOf(PlaybackSource(ProviderId.LOCAL, "$artist-$n", isPlayable = true, handle = PlaybackHandle.ProviderPlayback(ProviderId.LOCAL, "$artist-$n"))),
)

@OptIn(ExperimentalCoroutinesApi::class)
class SmartMixFeedTest {
    private val files = listOf("Ada", "Bram", "Cleo").flatMap { artist -> List(6) { mixFile(artist, it) } }

    /** Every file played twice, one evening per day, all three artists together. */
    private fun evenings() = (1..2).flatMap { daysAgo ->
        files.mapIndexed { i, track -> Listen(track.canonicalId, NOW - daysAgo * DAY + i * 240_000L, 200_000, true) }
    }

    private class Rig(scope: TestScope, files: List<Track>, listens: List<Listen>) {
        val local = MutableStateFlow(emptyList<Track>())
        val history = MutableStateFlow(PlayHistory.EMPTY)
        val day = MutableStateFlow(NOW / DAY)
        val favorites = MutableStateFlow(emptySet<String>())
        var log = ListenLog(listens, files)
        var reads = 0
        val feed = SmartMixFeed(
            local = local,
            favorites = favorites,
            remembered = MutableStateFlow(emptyList()),
            liked = MutableStateFlow(emptyList()),
            history = history,
            readListens = { reads += 1; log },
            clock = { NOW },
            scope = scope.backgroundScope,
            day = day,
            workContext = StandardTestDispatcher(scope.testScheduler),
        )

        /** The last build; fails before the first. */
        val mixes get() = checkNotNull(feed.mixes.value)
    }

    @Test
    fun buildsOnceTheLibraryHasSettled() = runTest {
        val rig = Rig(this, files, evenings())
        runCurrent()
        rig.local.value = files.take(6)
        advanceTimeBy(500)
        rig.local.value = files
        advanceTimeBy(SMART_MIX_SETTLE_MS - 1)
        assertEquals(null, rig.feed.mixes.value)

        advanceTimeBy(2)
        runCurrent()

        assertEquals(1, rig.mixes.size)
        assertEquals(1, rig.reads)
    }

    @Test
    fun aNewListenRebuildsWithoutTheSongJustPlayed() = runTest {
        val rig = Rig(this, files, evenings())
        rig.local.value = files
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()
        assertTrue("local:Ada-0" in rig.mixes.single().tracks.map { it.canonicalId })

        rig.log = rig.log.copy(listens = rig.log.listens + Listen("local:Ada-0", NOW - HOUR, 200_000, true))
        rig.history.value = PlayHistory(emptyList(), mapOf("local:Ada-0" to NOW - HOUR))
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()

        assertFalse("local:Ada-0" in rig.mixes.single().tracks.map { it.canonicalId })
    }

    @Test
    fun theNextLocalDayRebuildsInANewOrder() = runTest {
        val rig = Rig(this, files, evenings())
        rig.local.value = files
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()
        val today = rig.mixes.single().tracks

        rig.day.value += 1
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()

        assertNotEquals(today, rig.mixes.single().tracks)
    }

    @Test
    fun aRestedSongReturnsWhileTheLibraryAndHistoryAreIdle() = runTest {
        val songId = "local:Ada-0"
        val noon = localEpochDay(NOW) * DAY - localUtcOffsetMs(NOW) + 12 * HOUR
        val heard = Listen(songId, noon - 3 * HOUR, 200_000, true)
        var reads = 0
        val feed = SmartMixFeed(
            local = MutableStateFlow(files),
            favorites = MutableStateFlow(emptySet()),
            remembered = MutableStateFlow(emptyList()),
            liked = MutableStateFlow(emptyList()),
            history = MutableStateFlow(PlayHistory.EMPTY),
            readListens = { reads += 1; ListenLog(evenings() + heard, files) },
            clock = { noon + testScheduler.currentTime },
            scope = backgroundScope,
            workContext = StandardTestDispatcher(testScheduler),
        )

        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        val firstMix = checkNotNull(feed.mixes.value).single()
        assertFalse(firstMix.tracks.any { it.canonicalId == songId })

        // There is no library or history update. Give the clock up to one more hourly tick.
        advanceTimeBy(2 * HOUR + LOCAL_DAY_POLL_MS + SMART_MIX_SETTLE_MS)
        val refreshed = checkNotNull(feed.mixes.value).single()
        assertEquals(firstMix.day, refreshed.day)
        assertTrue(refreshed.tracks.any { it.canonicalId == songId }, "the four-hour rest ended")
        assertEquals(1, reads)
    }

    @Test
    fun theDayTurnsOverWhenTheDeviceSleptThroughMidnight() = runTest {
        val oneAm = localEpochDay(NOW) * DAY - localUtcOffsetMs(NOW) + HOUR
        var wall = oneAm
        val days = mutableListOf<Long>()
        backgroundScope.launch { localDays { wall }.collect { days += it } }
        runCurrent()

        // Asleep: the wall clock moves a day on while coroutine time, like a monotonic clock, barely moves.
        wall += DAY
        advanceTimeBy(10 * 60_000L)

        assertEquals(listOf(localEpochDay(oneAm), localEpochDay(oneAm + DAY)), days)
    }

    @Test
    fun aListenShowsWhileTheLibraryKeepsChangingThroughACoverPass() = runTest {
        val rig = Rig(this, files, evenings())
        rig.local.value = files
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()
        assertTrue("local:Ada-0" in rig.mixes.single().tracks.map { it.canonicalId })

        // A cover pass republishes the library every 300 ms for a minute.
        backgroundScope.launch {
            repeat(200) { pass ->
                rig.local.value = files.mapIndexed { i, track -> if (i <= pass % files.size) track.copy(localContentKey = "key-$pass-$i") else track }
                delay(300)
            }
        }
        rig.log = rig.log.copy(listens = rig.log.listens + Listen("local:Ada-0", NOW - HOUR, 200_000, true))
        rig.history.value = PlayHistory(emptyList(), mapOf("local:Ada-0" to NOW - HOUR))
        advanceTimeBy(SMART_MIX_MAX_WAIT_MS + 1)
        runCurrent()

        assertFalse("local:Ada-0" in rig.mixes.single().tracks.map { it.canonicalId })
    }

    @Test
    fun aHeartOrARescanRebuildsWithoutRereadingHistory() = runTest {
        val rig = Rig(this, files, evenings())
        rig.local.value = files
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()
        assertEquals(1, rig.mixes.size)

        rig.favorites.value = setOf("local:Ada-0")
        // Cleo's files leave the scan: two artists are too few for a mix.
        rig.local.value = files.filterNot { it.artists.first().name == "Cleo" }
        advanceTimeBy(SMART_MIX_SETTLE_MS + 1)
        runCurrent()

        assertEquals(emptyList(), rig.mixes)
        assertEquals(1, rig.reads)
    }
}
