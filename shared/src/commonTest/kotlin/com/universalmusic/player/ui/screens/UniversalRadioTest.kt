package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioDistance
import com.universalmusic.player.domain.radio.RadioFamiliarity
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioPath
import com.universalmusic.player.domain.radio.RadioReason
import com.universalmusic.player.domain.radio.RadioSpec
import com.universalmusic.player.platform.localEpochDay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UniversalRadioTest {
    private val songs = List(13) { track("Track $it", "Band", provider = ProviderId.LOCAL) }
    private val reason = RadioReason(listOf(RadioPath(RadioLane.LIBRARY, "a")), "Stellar Stellar")
    private val spec = RadioSpec("station", "Morning", listOf(songs.first().toPersisted(1)))
    private val queue = MutableStateFlow(PlaybackQueue(listOf(QueueItem("seed", songs.first()))))
    private val station = MutableStateFlow<RadioSpec?>(spec)

    @Test fun seedsSpanTheWholePageWithoutRepeatsOrUnavailableSongs() {
        val missing = songs[1].copy(canonicalId = "missing", sources = emptyList())
        assertEquals(listOf(0, 3, 6, 9, 12).map(songs::get), stationSeeds(listOf(missing) + songs + songs))
        assertEquals(songs.take(3), stationSeeds(songs.take(3)))
        assertTrue(stationSeeds(listOf(missing)).isEmpty())
    }

    @Test fun reasonsHaveStableProviderOrderAndPlainLanguage() {
        assertEquals("Like Stellar Stellar, from your library", reason.line())
        assertEquals("Sounds like Stellar Stellar", reason.copy(paths = listOf(RadioPath(RadioLane.SOUND, "seed"))).line())
        assertEquals("Like Dramaturgy, on Spotify and YouTube radio",
            reason.copy(paths = listOf(RadioPath(RadioLane.YOUTUBE, "seed"), RadioPath(RadioLane.SPOTIFY, "seed")), seedTitle = "Dramaturgy").line())
    }

    @Test fun manuallyAddedCopiesAreNeverLabelledAsStationPicks() {
        val radio = spec.copy(reasons = mapOf(songs[1].canonicalId to reason))
        val current = PlaybackQueue(listOf(QueueItem("seed", songs[0]), QueueItem("pick", songs[1]), QueueItem("manual", songs[2])))
        assertEquals(mapOf(songs[1].canonicalId to reason), radio.reasonsIn(current))
        val duplicate = current.copy(items = current.items + QueueItem("repeat", songs[1]))
        assertTrue(radio.reasonsIn(duplicate).isEmpty())
    }

    @Test fun dialsComposeBeforeAcknowledgementAndWaitForARealStationEntry() = runTest {
        val calls = mutableListOf<RadioDials>()
        val presenter = StationPresenter(station, queue, { calls += it }, backgroundScope)
        presenter.change(spec.id) { it.copy(distance = RadioDistance.FAR) }
        presenter.change(spec.id) { it.copy(familiarity = RadioFamiliarity.MINE) }
        presenter.change(spec.id) { it }
        runCurrent()
        val target = RadioDials(RadioFamiliarity.MINE, RadioDistance.FAR)
        assertEquals(listOf(RadioDials(distance = RadioDistance.FAR), target), calls)
        assertEquals(target, presenter.state.value?.dials)
        assertTrue(presenter.state.value!!.updating)
        station.value = spec.copy(dials = target)
        queue.value = PlaybackQueue(queue.value.items + QueueItem("manual", songs[1]))
        runCurrent()
        assertTrue(presenter.state.value!!.updating)
        queue.value = PlaybackQueue(queue.value.items + QueueItem("station", songs[2]))
        station.value = spec.copy(dials = target, reasons = mapOf(songs[2].canonicalId to reason))
        runCurrent()
        assertFalse(presenter.state.value!!.updating)
        station.value = null
        runCurrent()
        assertNull(presenter.state.value)
    }

    @Test fun aDialThatFindsNothingStopsTheSearchNoteAndKeepsTheFooter() = runTest {
        val presenter = StationPresenter(station, queue, {}, backgroundScope)
        presenter.change(spec.id) { it.copy(familiarity = RadioFamiliarity.MINE) }
        runCurrent()
        station.value = spec.copy(dials = RadioDials(RadioFamiliarity.MINE), dry = true)
        runCurrent()
        assertFalse(presenter.state.value!!.updating)
        assertTrue(presenter.state.value!!.spec.dry)
    }

    @Test fun aFailedRefillDoesNotLeaveTheNextStationBusy() = runTest {
        val presenter = StationPresenter(station, queue, {}, backgroundScope)
        presenter.change(spec.id) { it.copy(distance = RadioDistance.CLOSE) }
        advanceTimeBy(30_001)
        assertFalse(presenter.state.value!!.updating)
        presenter.change(spec.id) { it.copy(distance = RadioDistance.FAR) }
        station.value = spec.copy(id = "next")
        runCurrent()
        assertEquals(RadioDials(), presenter.state.value!!.dials)
        assertFalse(presenter.state.value!!.updating)
    }

    @Test fun rewindGroupsByLocalStartAndKeepsRepeats() {
        val start = 1_798_122_600_000L
        val order = listOf(songs[1], songs[0], songs[1])
        val first = ListeningSitting("one", start, start + 900_000, order, 800_000, listOf("Camellia", "Mili"))
        val second = first.copy(id = "two", startedAtMs = start + 86_400_000)
        val rows = rewindEntries(listOf(first, second, first.copy(tracks = emptyList())), localEpochDay(second.startedAtMs))
        assertEquals(listOf("Today", "Yesterday"), rows.map { it.day })
        assertEquals(order, rows.last().sitting.tracks)
        assertTrue(rows.last().summary.endsWith("3 songs · Camellia, Mili"))
    }
}
