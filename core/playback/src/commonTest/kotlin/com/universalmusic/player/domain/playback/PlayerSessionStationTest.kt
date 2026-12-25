package com.universalmusic.player.domain.playback

import com.universalmusic.player.data.session.ListeningRestore
import com.universalmusic.player.data.session.PersistedQueueItem
import com.universalmusic.player.data.session.PublicationOrigin
import com.universalmusic.player.data.session.SessionSnapshot
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.domain.continuation.QueueContinuation
import com.universalmusic.player.domain.continuation.SourceRadio
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioDistance
import com.universalmusic.player.domain.radio.RadioSpec
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSessionStationTest {
    // Stations and radios

    @Test
    fun aStationIsPublishedBesideTheRadioAndReadAgainAfterEveryBatch() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        assertEquals(listOf("a", "b", "c"), rig.session.station.value?.played)
        assertNull(rig.session.radio.value)

        rig.session.play(listOf(song("x"), song("y")), continuation = SourceRadio(ProviderId.YOUTUBE_MUSIC, { _, _ -> emptyList() }, lowWater = 0))
        runCurrent()
        assertNull(rig.session.station.value)
        assertEquals(ProviderId.YOUTUBE_MUSIC, rig.session.radio.value)
    }

    @Test
    fun aFinishedStationIsDroppedAndNextGoesWithIt() = runTest {
        val rig = rig()
        rig.station.finish()
        rig.start()
        assertNull(rig.session.station.value)
        assertFalse(rig.session.canSkipNext())
        rig.engine.emitEnded()
        runCurrent()
        assertFalse(rig.session.nowPlaying.value.isPlaying)
        assertEquals(1, rig.station.requests.size)
    }

    // Saving and restoring

    @Test
    fun theStationIsSavedInTheSameCommitAsItsSongs() = runTest {
        val store = FakeListeningStore()
        val rig = rig(store)
        rig.session.initializePersistence()
        val batch = rig.station.answer()
        rig.start()
        batch.complete(listOf(song("a"), song("b")))
        rig.settle()

        val withSongs = store.commits.map { it.snapshot }.filter { it.items.size == 3 }
        val without = store.commits.map { it.snapshot }.filter { it.items.size == 1 }
        assertTrue(without.isNotEmpty() && without.all { it.station?.played == emptyList<String>() })
        assertTrue(withSongs.isNotEmpty() && withSongs.all { it.station?.played == listOf("a", "b") })
        assertEquals(rig.ids("a", "b"), store.restore.snapshot.station?.queued)
        assertNull(store.restore.snapshot.radio)
    }

    @Test
    fun aDialOrSteeringChangeAloneIsSavedAtOnce() = runTest {
        val store = FakeListeningStore()
        val rig = rig(store)
        rig.session.initializePersistence()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.settle()
        val revision = rig.session.localRevision
        rig.station.station = rig.station.station.copy(dials = RadioDials(distance = RadioDistance.FAR))
        assertEquals(RadioDistance.BALANCED, rig.session.station.value?.dials?.distance)

        rig.session.stationChanged()
        runCurrent()

        assertEquals(RadioDistance.FAR, rig.session.station.value?.dials?.distance)
        assertEquals(RadioDistance.FAR, store.restore.snapshot.station?.dials?.distance)
        assertEquals(rig.ids("a", "b", "c"), store.restore.snapshot.station?.queued)
        assertEquals(revision, rig.session.localRevision, "steering is not a listening change of its own")
    }

    @Test
    fun aRestoredStationStillKnowsItsOwnSongs() = runTest {
        val store = FakeListeningStore()
        val before = rig(store)
        before.session.initializePersistence()
        before.station.answer("a", "b", "c")
        before.start()
        before.session.addToQueue(song("mine"))
        before.settle()

        val rebuilt = mutableListOf<RadioSpec>()
        val restoredStation = FakeStation()
        val after = rig(FakeListeningStore(store.restore), restoredStation, stationFor = { spec ->
            rebuilt += spec
            restoredStation.also { it.station = spec }
        })
        after.session.initializePersistence()
        assertEquals(listOf("a", "b", "c"), rebuilt.single().played)
        assertNotNull(after.session.station.value)
        assertEquals(0, restoredStation.requests.size, "a paused restore asks for nothing")

        restoredStation.answer("new")
        after.session.refreshStation()
        runCurrent()
        assertEquals(listOf("seed", "mine", "new"), after.titles())
        assertFalse(after.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun aStationThatCannotBeRebuiltLetsTheRestoredQueueEnd() = runTest {
        val saved = SessionSnapshot(items = listOfItems("saved"), station = stationSpec())
            .let { ListeningRestore(it, PublicationOrigin.LOCAL) }
        val rig = rig(FakeListeningStore(saved), stationFor = { null })
        rig.session.initializePersistence()
        assertNull(rig.session.station.value)
        assertFalse(rig.session.canSkipNext())
    }

    // Refreshing

    @Test
    fun aRefreshReplacesOnlyTheStationsOwnUnheardSongs() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c", "d")
        rig.start()
        rig.session.addToQueue(song("mine"))
        rig.session.moveInQueue(from = 3, to = 1) // the listener wants c next
        rig.session.skipToNext()
        runCurrent()
        rig.session.skipToPrevious()
        runCurrent()
        assertEquals(listOf("seed", "c", "a", "b", "d", "mine"), rig.titles())
        val playing = rig.session.nowPlaying.value
        val starts = rig.engine.starts

        rig.station.answer("e", "f")
        rig.session.refreshStation()
        assertEquals(listOf("seed", "c", "mine"), rig.titles(), "gone at once, before the new batch")
        runCurrent()

        assertEquals(listOf("seed", "c", "mine", "e", "f"), rig.titles())
        assertEquals(listOf("a", "b", "d"), rig.station.returned)
        assertEquals(playing.queueItemId, rig.session.nowPlaying.value.queueItemId)
        assertTrue(rig.session.nowPlaying.value.isPlaying)
        assertEquals(starts, rig.engine.starts, "the current song is not interrupted")
    }

    @Test
    fun aStationSongThatHasPlayedStaysAfterGoingBack() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.skipToNext()
        runCurrent()
        rig.session.skipToPrevious()
        runCurrent()
        rig.station.answer("new")
        rig.session.refreshStation()
        runCurrent()
        assertEquals(listOf("seed", "a", "new"), rig.titles())
    }

    @Test
    fun aSongMovedInPlaybackOrderCountsAsTheListenersOwn() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.moveInPlaybackOrder(3, 1)
        rig.station.answer("new")
        rig.session.refreshStation()
        runCurrent()
        assertEquals(listOf("seed", "c", "new"), rig.titles())
    }

    @Test
    fun aRefreshUnderShuffleKeepsTheOrderOfWhatStays() = runTest {
        val rig = rig()
        rig.session.toggleShuffle()
        rig.station.answer("a", "b", "c")
        rig.session.play(listOf(song("seed"), song("mine1"), song("mine2")), continuation = rig.station)
        runCurrent()
        val stationIds = rig.ids("a", "b", "c").toSet()
        val orderBefore = rig.session.queueState.value.let { q -> q.playbackOrder().map { q.items[it].id } }
        rig.station.answer("d", "e")
        rig.session.refreshStation()
        runCurrent()

        val queue = rig.session.queueState.value
        val order = queue.playbackOrder().map { queue.items[it] }
        assertEquals(orderBefore.filter { it !in stationIds }, order.take(3).map { it.id })
        assertEquals(setOf("d", "e"), order.drop(3).map { it.track.title }.toSet())
        assertEquals("seed", queue.current?.track?.title)
        assertEquals(queue.items.indices.toSet(), queue.shuffleOrder.toSet())
    }

    @Test
    fun undoDoesNotBringBackSongsFromBeforeARefresh() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.addToQueue(song("mine"))
        rig.session.clearUpcoming()
        rig.station.answer("new")
        rig.session.refreshStation()
        runCurrent()
        assertEquals(listOf("seed", "new"), rig.titles())
        assertEquals(emptyList(), rig.station.returned, "the listener cleared them, so they are not offered again")

        assertTrue(rig.session.undoQueueEdit())
        runCurrent()
        assertEquals(listOf("seed", "mine", "new"), rig.titles())
    }

    @Test
    fun thereIsNothingToUndoWhenOnlyStationSongsWereCleared() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.clearUpcoming()
        rig.station.answer("new")
        rig.session.refreshStation()
        runCurrent()
        assertFalse(rig.session.undoQueueEdit())
        assertEquals(listOf("seed", "new"), rig.titles())
    }

    @Test
    fun aDialChangeDuringARefillDropsTheOldAnswerWhole() = runTest {
        val rig = rig()
        val old = rig.station.answer()
        rig.start()
        val fresh = rig.station.answer()
        rig.station.station = rig.station.station.copy(dials = RadioDials(distance = RadioDistance.FAR))
        rig.session.refreshStation()
        runCurrent()
        old.complete(listOf(song("old")))
        runCurrent()
        assertEquals(listOf("seed"), rig.titles())
        fresh.complete(listOf(song("fresh")))
        runCurrent()
        assertEquals(listOf("seed", "fresh"), rig.titles())
        assertEquals(listOf("fresh"), rig.session.station.value?.played)
        assertEquals(RadioDistance.FAR, rig.session.station.value?.dials?.distance)
    }

    @Test
    fun anAnswerThatLandsAfterTheRefreshGoesBackToTheStation() = runTest {
        val rig = rig()
        val stubborn = object : QueueContinuation by rig.station {
            // Ignores cancellation, as a blocking request on the work thread does.
            override suspend fun nextBatch(queue: PlaybackQueue) = withContext(NonCancellable) { rig.station.nextBatch(queue) }
        }
        val old = rig.station.answer()
        rig.session.play(listOf(song("seed")), continuation = stubborn)
        runCurrent()
        rig.station.answer("fresh")
        rig.session.refreshStation()
        rig.session.refreshStation()
        runCurrent()
        assertEquals(1, rig.station.requests.size, "the next request waits its turn")
        old.complete(listOf(song("old")))
        runCurrent()
        assertEquals(listOf("seed", "fresh"), rig.titles())
        assertEquals(listOf("old"), rig.station.returned)
        assertEquals(1, rig.station.mostAtOnce)
        assertEquals(listOf("fresh"), rig.session.station.value?.played)
    }

    @Test
    fun aQueueClearedDuringARefillStaysEmpty() = runTest {
        val rig = rig()
        val late = rig.station.answer()
        rig.start()
        rig.session.clearQueue()
        late.complete(listOf(song("late")))
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(emptyList(), rig.titles())
        assertNull(rig.session.station.value)
        assertEquals(1, rig.station.requests.size)
    }

    @Test
    fun aSongQueuedByHandDuringTheRefillIsNotAddedTwice() = runTest {
        val rig = rig()
        val batch = rig.station.answer()
        rig.start()
        rig.session.addToQueue(song("a"))
        batch.complete(listOf(song("a"), song("b")))
        runCurrent()
        assertEquals(listOf("seed", "a", "b"), rig.titles())
    }

    @Test
    fun aBatchOfOnlySongsQueuedByHandIsAskedForAgain() = runTest {
        val rig = rig()
        val batch = rig.station.answer()
        rig.station.answer("b")
        rig.start()
        rig.session.addToQueue(song("a"))
        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals(listOf("seed", "a", "b"), rig.titles())
    }

    // Waiting at the end

    @Test
    fun nextAtTheTailAsksAgainAtOnceAndKeepsTheSongPlayingMeanwhile() = runTest {
        val rig = rig()
        rig.station.fail()
        rig.start()
        assertEquals(1, rig.station.requests.size)
        assertTrue(rig.session.canSkipNext())
        val batch = rig.station.answer()

        rig.session.skipToNext()
        runCurrent()
        assertEquals(2, rig.station.requests.size, "without waiting for the retry")
        assertEquals("seed", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)

        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals("a", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun nextThatFindsNothingLeavesTheSongPlaying() = runTest {
        val rig = rig()
        rig.station.fail(times = 2)
        rig.start()
        rig.session.skipToNext()
        runCurrent()
        assertEquals("seed", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
        assertFalse(rig.session.nowPlaying.value.buffering)
        assertEquals(EngineStatus.PLAYING, rig.engine.state.value.status)
    }

    @Test
    fun aRefreshWhileTheQueueWaitsHandsTheWaitToTheNewRequest() = runTest {
        val rig = rig()
        val old = rig.station.answer()
        rig.start()
        rig.engine.emitEnded()
        runCurrent()
        assertTrue(rig.session.nowPlaying.value.buffering, "waiting shows as loading")

        val fresh = rig.station.answer()
        rig.session.refreshStation()
        runCurrent()
        assertTrue(rig.session.nowPlaying.value.buffering, "a replaced refill does not end the wait")
        old.complete(listOf(song("old")))
        runCurrent()
        assertEquals("seed", rig.title())

        fresh.complete(listOf(song("fresh")))
        runCurrent()
        assertEquals("fresh", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun aSkipDuringARefillThenADialChangePlaysTheNewAnswer() = runTest {
        val rig = rig()
        rig.station.answer()
        rig.start()
        rig.session.skipToNext()
        val fresh = rig.station.answer()
        rig.session.refreshStation()
        runCurrent()
        assertEquals("seed", rig.title())
        fresh.complete(listOf(song("fresh")))
        runCurrent()
        assertEquals("fresh", rig.title())
        assertEquals(1, rig.titles().count { it == "fresh" })
    }

    @Test
    fun pauseEndsTheWaitAndPlayGoesOnWithWhatArrivedMeanwhile() = runTest {
        for (stop in listOf(false, true)) {
            val rig = rig()
            val batch = rig.station.answer()
            rig.start()
            rig.engine.emitEnded()
            runCurrent()
            if (stop) rig.session.stopTransport() else rig.session.togglePlayPause()
            runCurrent()
            assertFalse(rig.session.nowPlaying.value.buffering)

            batch.complete(listOf(song("a")))
            runCurrent()
            assertEquals("seed", rig.title(), "nothing starts by itself after a pause")
            assertFalse(rig.session.nowPlaying.value.isPlaying)
            assertEquals(listOf("seed", "a"), rig.titles())

            rig.session.playTransport()
            runCurrent()
            assertEquals("a", rig.title())
        }
    }

    @Test
    fun pausingAfterNextAtTheTailKeepsTheSongAndItsPlace() = runTest {
        val rig = rig()
        val batch = rig.station.answer()
        rig.start()
        rig.engine.state.value = rig.engine.state.value.copy(positionMs = 400)
        runCurrent()
        rig.session.skipToNext()
        runCurrent()
        rig.session.pauseTransport()
        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals("seed" to 400L, rig.title() to rig.session.nowPlaying.value.positionMs)
        assertFalse(rig.session.nowPlaying.value.isPlaying)
        rig.session.playTransport()
        runCurrent()
        assertEquals("seed", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun aPauseFromTheNotificationWhileNextWaitsIsKept() = runTest {
        val rig = rig()
        val batch = rig.station.answer()
        rig.start()
        rig.session.skipToNext()
        runCurrent()
        rig.engine.pause()
        runCurrent()
        rig.session.nowPlaying.value.let { assertFalse(it.isPlaying || it.buffering) }
        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals("seed", rig.title())
        assertFalse(rig.session.nowPlaying.value.isPlaying)
        rig.session.playTransport()
        runCurrent()
        assertEquals("seed", rig.title())
        assertEquals(1, rig.engine.starts)
    }

    @Test
    fun aRefreshMeantForAnEarlierStationLeavesThisOneAlone() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.refreshStation("another")
        runCurrent()
        assertEquals(listOf("seed", "a", "b", "c"), rig.titles())
        assertEquals(1, rig.station.requests.size)
    }

    @Test
    fun aDryStationOffersNoNextAtTheEnd() = runTest {
        val rig = rig()
        rig.station.answer().completeExceptionally(IllegalStateException("nothing under this dial"))
        rig.station.station = rig.station.station.copy(dry = true)
        rig.start()
        assertTrue(rig.session.station.value!!.dry)
        assertFalse(rig.session.canSkipNext())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
    }

    // Outages

    @Test
    fun aRestartDuringAnOutageDoesNotReplayTheFinishedSong() = runTest {
        val store = FakeListeningStore()
        val before = rig(store)
        before.session.initializePersistence()
        before.station.fail(times = 2)
        before.start()
        before.engine.emitEnded()
        before.settle()
        assertTrue(store.restore.snapshot.station!!.awaiting)

        val restored = FakeStation()
        val after = rig(FakeListeningStore(store.restore), restored, stationFor = { restored })
        after.session.initializePersistence()
        restored.answer("a", "b", "c")
        after.session.playTransport()
        runCurrent()
        assertEquals("a", after.title())
        assertTrue(after.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun aFailedBatchIsTriedAgainAfterFiveFifteenAndThenEverySixtySeconds() = runTest {
        val rig = rig()
        rig.station.fail(times = 5)
        rig.start()
        assertNotNull(rig.session.station.value)
        for ((waitMs, asked) in listOf(5_000L to 2, 15_000L to 3, 60_000L to 4, 60_000L to 5)) {
            advanceTimeBy(waitMs - 1)
            runCurrent()
            assertEquals(asked - 1, rig.station.requests.size)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(asked, rig.station.requests.size)
        }
        rig.station.answer("a", "b", "c")
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf("seed", "a", "b", "c"), rig.titles())
        advanceTimeBy(600_000)
        assertEquals(6, rig.station.requests.size, "an answered station is left alone until it runs low")
    }

    @Test
    fun theNextSongAsksWithoutWaitingForTheRetry() = runTest {
        val rig = rig()
        rig.station.fail()
        rig.session.play(listOf(song("one"), song("two")), continuation = rig.station)
        runCurrent()
        rig.station.answer("a", "b", "c")
        rig.engine.emitEnded()
        runCurrent()
        assertEquals("two", rig.title())
        assertEquals(listOf("one", "two", "a", "b", "c"), rig.titles())
        advanceTimeBy(120_000)
        assertEquals(2, rig.station.requests.size, "the pending retry was dropped")
    }

    @Test
    fun aPausedQueueIsRetriedWhenItPlaysAgain() = runTest {
        val rig = rig()
        rig.station.fail()
        rig.start()
        rig.session.pauseTransport()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(1, rig.station.requests.size)

        rig.station.answer("a", "b", "c")
        rig.engine.resume() // from the notification, past the session
        runCurrent()
        assertEquals(listOf("seed", "a", "b", "c"), rig.titles())
    }

    @Test
    fun aQueueFilledByHandNeedsNoRetry() = runTest {
        val rig = rig()
        rig.station.fail()
        rig.start()
        repeat(3) { rig.session.addToQueue(song("mine$it")) }
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(1, rig.station.requests.size)
    }

    @Test
    fun anOutageStopsAtTheEndWithTheStationAttachedAndPlayGoesOnOnceABatchArrives() = runTest {
        val rig = rig()
        rig.station.fail(times = 2)
        rig.start()
        rig.engine.emitEnded()
        runCurrent()
        assertEquals("seed", rig.title())
        rig.session.nowPlaying.value.let { assertFalse(it.isPlaying || it.buffering) }
        assertNotNull(rig.session.station.value)
        assertTrue(rig.session.canSkipNext())

        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(2, rig.station.requests.size, "nobody is listening, so nothing is asked")

        rig.station.answer("a", "b", "c")
        rig.session.playTransport()
        runCurrent()
        assertEquals("a", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
    }

    @Test
    fun playDuringTheOutageAsksTheStationAgain() = runTest {
        val rig = rig()
        rig.station.fail(times = 2)
        rig.start()
        rig.engine.emitEnded()
        runCurrent()
        val batch = rig.station.answer()
        rig.session.playTransport()
        runCurrent()
        assertEquals(3, rig.station.requests.size)
        assertTrue(rig.session.nowPlaying.value.buffering)
        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals("a", rig.title())
    }

    @Test
    fun aStationsOwnTimeoutIsAnOutageNotTheEndOfItsRefills() = runTest {
        val rig = rig()
        var asked = 0
        val slow = object : QueueContinuation {
            override val lowWater = 2
            override val station = stationSpec()
            override suspend fun nextBatch(queue: PlaybackQueue): List<Track> =
                if (++asked == 1) withTimeout(8_000) { kotlinx.coroutines.awaitCancellation() } else listOf(song("a"))
        }
        rig.session.play(listOf(song("seed")), continuation = slow)
        runCurrent()
        advanceTimeBy(13_001)
        runCurrent()
        assertEquals(listOf("seed", "a"), rig.titles())
    }

    @Test
    fun aSearchRadioRetriesAfterAnOutageToo() = runTest {
        val rig = rig()
        var offline = true
        val radio = SourceRadio(ProviderId.YOUTUBE_MUSIC, { _, _ -> if (offline) error("offline") else listOf(song("mix")) })
        rig.session.play(listOf(song("seed")), continuation = radio)
        advanceTimeBy(2_000) // its own three tries
        assertEquals(ProviderId.YOUTUBE_MUSIC, rig.session.radio.value)
        assertFalse(rig.session.canSkipNext(), "only a station offers Next at the end")
        offline = false
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf("seed", "mix"), rig.titles())
    }

    // Repeat All

    @Test
    fun repeatAllStillRefillsAStationAndOnlyLoopsWhenItCannotAnswer() = runTest {
        val rig = rig()
        rig.session.setRepeat(RepeatMode.ALL)
        rig.station.answer("a")
        rig.station.fail()
        rig.start()
        assertEquals(listOf("seed", "a"), rig.titles())

        rig.engine.emitEnded()
        runCurrent()
        assertEquals("a", rig.title())
        rig.engine.emitEnded()
        runCurrent()
        assertEquals("seed", rig.title(), "during an outage the queue loops as Repeat All asks")
        assertTrue(rig.session.nowPlaying.value.isPlaying)
        assertNotNull(rig.session.station.value)
    }

    @Test
    fun repeatAllPreparesNoGaplessLoopWhileABatchIsOnItsWay() = runTest {
        val rig = gaplessRig()
        rig.session.setRepeat(RepeatMode.ALL)
        rig.session.play(listOf(song("one"), song("two")), startIndex = 1, continuation = rig.station.also { it.answer("a", "b", "c") })
        runCurrent()
        assertNotNull(rig.engine.prepared)
        rig.station.answer()

        rig.session.refreshStation()
        runCurrent()

        assertEquals(listOf("one", "two"), rig.titles())
        assertNull(rig.engine.prepared, "the queue must not loop past the songs being looked for")
    }

    @Test
    fun repeatAllWaitsForABatchOnItsWayInsteadOfReplayingTheSeed() = runTest {
        val rig = rig()
        rig.session.setRepeat(RepeatMode.ALL)
        val batch = rig.station.answer()
        rig.start()
        rig.engine.emitEnded()
        runCurrent()
        assertTrue(rig.session.nowPlaying.value.buffering)
        batch.complete(listOf(song("a"), song("b"), song("c")))
        runCurrent()
        assertEquals("a", rig.title())
    }

    // Gapless successors

    @Test
    fun aRefreshDropsThePreparedSuccessorBeforeItCanBeCrossedInto() = runTest {
        val rig = gaplessRig()
        rig.station.answer("a", "b", "c")
        rig.start()
        assertEquals(rig.ids("a").single(), rig.engine.prepared?.itemId)
        val fresh = rig.station.answer()

        rig.session.refreshStation()
        assertNull(rig.engine.prepared, "invalidated in the same step, not when the queue flow is collected")
        fresh.complete(listOf(song("d")))
        runCurrent()
        assertEquals(rig.ids("d").single(), rig.engine.prepared?.itemId)
        assertEquals(1, rig.engine.starts)
    }

    @Test
    fun crossingIntoARemovedSuccessorFallsSilentWhileTheStationAnswers() = runTest {
        val rig = gaplessRig()
        rig.station.answer("a", "b", "c")
        rig.start()
        val removed = assertNotNull(rig.engine.prepared)
        val fresh = rig.station.answer()
        rig.session.refreshStation()
        rig.engine.cross(removed) // mpv or Exo had already moved on
        runCurrent()

        assertNotEquals(EngineStatus.PLAYING, rig.engine.state.value.status, "the removed song must not be heard")
        assertEquals("seed", rig.title())
        assertTrue(rig.session.nowPlaying.value.buffering)

        fresh.complete(listOf(song("d")))
        runCurrent()
        assertEquals("d", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)
        assertEquals(2, rig.engine.starts)
    }

    // Starting from the current song

    @Test
    fun aStationAboutTheSongPlayingLeavesItPlaying() = runTest {
        val rig = rig()
        rig.session.play(listOf(song("seed"), song("next")))
        runCurrent()
        rig.station.answer("a", "b", "c")
        rig.session.playStation(song("seed"), rig.station)
        runCurrent()
        assertEquals(1, rig.engine.starts)
        assertEquals(listOf("seed", "a", "b", "c"), rig.titles())
        assertNotNull(rig.session.station.value)
    }

    @Test
    fun aStationAboutAnotherOrAPausedSongStartsIt() = runTest {
        val rig = rig()
        rig.session.play(listOf(song("seed"), song("next")))
        runCurrent()
        rig.session.pauseTransport()
        runCurrent()
        rig.station.answer("a", "b", "c")
        rig.session.playStation(song("seed"), rig.station)
        runCurrent()
        assertTrue(rig.session.nowPlaying.value.isPlaying)
        assertEquals(listOf("seed", "a", "b", "c"), rig.titles())

        val other = FakeStation(stationSpec("other")).also { it.answer("x", "y", "z") }
        rig.session.playStation(song("other"), other)
        runCurrent()
        assertEquals("other", rig.title())
        assertEquals(listOf("other", "x", "y", "z"), rig.titles())
    }

    // Rewind

    @Test
    fun loadPausedReplacesTheQueueInSilence() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.loadPaused(listOf(song("x"), song("y"), song("z")), startIndex = 1)
        runCurrent()
        assertEquals(listOf("x", "y", "z"), rig.titles())
        assertEquals("y", rig.title())
        rig.session.nowPlaying.value.let { assertFalse(it.isPlaying || it.buffering) }
        assertNotEquals(EngineStatus.PLAYING, rig.engine.state.value.status)
        assertNull(rig.session.station.value)
        assertEquals(1, rig.engine.starts)

        rig.session.playTransport()
        runCurrent()
        assertEquals("y", rig.title())
        assertTrue(rig.session.nowPlaying.value.isPlaying)

        rig.session.loadPaused(emptyList())
        runCurrent()
        assertTrue(rig.session.nowPlaying.value.isPlaying, "nothing to load changes nothing")
    }

    @Test
    fun aSongShownPausedStartsWhereItWasScrubbedTo() = runTest {
        val rig = rig()
        rig.station.answer("a", "b", "c")
        rig.start()
        rig.session.loadPaused(listOf(song("x")))
        runCurrent()
        assertEquals(EngineStatus.PAUSED, rig.engine.also { it.state.value = it.state.value.copy(status = EngineStatus.PAUSED) }.state.value.status)
        rig.session.seekTo(60_000)
        rig.session.playTransport()
        runCurrent()
        assertEquals("x", rig.title())
        assertEquals(60_000, rig.engine.state.value.positionMs)
    }

    @Test
    fun loadPausedDropsARefillAndIsSaved() = runTest {
        val store = FakeListeningStore()
        val rig = rig(store)
        rig.session.initializePersistence()
        val late = rig.station.answer()
        rig.start()
        rig.session.loadPaused(listOf(song("x")))
        late.complete(listOf(song("late")))
        rig.settle()
        assertEquals(listOf("yt:x"), store.restore.snapshot.items.map { it.track.canonicalId })
        assertNull(store.restore.snapshot.station)
    }

    private class Rig(
        private val scope: TestScope,
        val session: PlayerSession,
        val engine: StationEngine,
        val station: FakeStation,
    ) {
        fun start() {
            session.play(listOf(song("seed")), continuation = station)
            scope.runCurrent()
        }

        fun titles() = session.queueState.value.items.map { it.track.title }
        fun title() = session.nowPlaying.value.track?.title
        fun ids(vararg titles: String) = session.queueState.value.items.filter { it.track.title in titles }.map { it.id }

        suspend fun settle() {
            scope.runCurrent()
            assertIs<FlushResult.Committed>(session.flushPersistence())
        }
    }

    private fun TestScope.rig(
        store: FakeListeningStore? = null,
        station: FakeStation = FakeStation(),
        stationFor: (RadioSpec) -> QueueContinuation? = { null },
    ): Rig {
        val engine = StationEngine()
        val session = PlayerSession(
            engine, DefaultSourceResolver(), backgroundScope,
            persistence = store?.let { NowPlayingRecorder(it, backgroundScope, EmptyCoroutineContext, clock = { 0 }) },
            clock = { 0 },
            stationFor = stationFor,
        )
        return Rig(this, session, engine, station)
    }

    /** Every song is a local file, so the engine is handed its successor ahead of the boundary. */
    private fun TestScope.gaplessRig(): Rig {
        val engine = StationEngine(supportsGapless = true)
        val asFile: (Track) -> Track = { track ->
            track.copy(sources = track.sources.map { it.copy(provider = ProviderId.LOCAL, handle = PlaybackHandle.Url("/${track.title}.flac")) })
        }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope, prepareTrack = asFile)
        return Rig(this, session, engine, FakeStation())
    }

    private fun listOfItems(vararg titles: String) = titles.map { PersistedQueueItem("q-$it", song(it).toPersisted(0)) }
}

internal class StationEngine(override val supportsGapless: Boolean = false) : PlaybackEngine {
    override val state = MutableStateFlow(EngineState())
    private var generation = 0L
    var starts = 0
        private set
    var prepared: PreparedPlayback? = null
        private set

    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        starts++
        generation = playGeneration
        state.value = EngineState(EngineStatus.PLAYING, durationMs = 200_000, playGeneration = playGeneration)
    }

    override fun prepareNext(next: PreparedPlayback?) {
        prepared = next
    }

    fun emitEnded() {
        state.value = state.value.copy(status = EngineStatus.ENDED, positionMs = 200_000)
    }

    fun position(ms: Long) {
        state.value = state.value.copy(positionMs = ms)
    }

    fun cross(into: PreparedPlayback) {
        val previous = generation++
        prepared = null
        state.value = EngineState(
            EngineStatus.PLAYING, durationMs = 200_000, playGeneration = generation,
            previousGeneration = previous, seamlessItemId = into.itemId,
        )
    }

    override fun pause() {
        state.value = state.value.copy(status = EngineStatus.PAUSED)
    }

    override fun resume() {
        state.value = state.value.copy(status = EngineStatus.PLAYING)
    }

    override fun seekTo(positionMs: Long) = position(positionMs)

    override fun stop() {
        state.value = EngineState(playGeneration = generation)
    }

    override fun setVolume(volume: Float) = Unit
}
