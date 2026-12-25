package com.universalmusic.player.domain.playback

import com.universalmusic.player.domain.continuation.QueueContinuation
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.Track
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class PlayerSessionStationRaceTest {
    /** Real threads: refreshes and skips from everywhere while batches arrive from the work pool. */
    @Test
    fun theQueueAndTheStationsBooksAgreeWhateverInterleaves() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "kainos-session-test") }
        val sessionDispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = Executors.newFixedThreadPool(4)
        val station = CountingStation()
        try {
            val session = PlayerSession(
                StationEngine(), DefaultSourceResolver(), scope,
                confineTo = sessionDispatcher, workContext = Dispatchers.Default,
            )
            session.playAwaitStarted(station)
            repeat(4) { worker ->
                pool.execute {
                    val random = Random(worker)
                    repeat(150) {
                        when (random.nextInt(4)) {
                            0, 1 -> session.refreshStation()
                            2 -> session.skipToNext()
                            else -> session.togglePlayPause()
                        }
                        Thread.sleep(random.nextLong(3))
                    }
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
            fun queued() = session.queueState.value.items.map { it.track.title } - "seed"
            // The last batch may still be on its way from the work pool to the session thread.
            withTimeoutOrNull(10_000) {
                while (station.running.get() > 0 || station.given.toSet() != queued().toSet()) delay(20)
            }

            val queued = queued()
            assertEquals(queued.distinct(), queued, "no song twice")
            assertEquals(station.given.toSet(), queued.toSet(), "every song given is queued or was handed back")
            assertEquals(1, station.mostAtOnce.get())
            assertNotNull(session.station.value)
            Unit
        } finally {
            pool.shutdownNow()
            scope.cancel()
            sessionDispatcher.close()
        }
    }

    private suspend fun PlayerSession.playAwaitStarted(station: QueueContinuation) {
        play(listOf(song("seed")), continuation = station)
        withTimeout(10_000) { while (!nowPlaying.value.isPlaying) delay(5) }
    }

    private class CountingStation : QueueContinuation {
        override val lowWater = 2
        override val station = stationSpec()
        val given: MutableSet<String> = java.util.Collections.synchronizedSet(linkedSetOf())
        val running = AtomicInteger()
        val mostAtOnce = AtomicInteger()
        private val next = AtomicInteger()

        override suspend fun nextBatch(queue: PlaybackQueue): List<Track> {
            val now = running.incrementAndGet()
            mostAtOnce.updateAndGet { maxOf(it, now) }
            try {
                delay(Random.nextLong(4))
                return List(3) { song("s${next.incrementAndGet()}") }.also { batch -> given += batch.map { it.title } }
            } finally {
                running.decrementAndGet()
            }
        }

        override fun takenBack(tracks: List<Track>) {
            given -= tracks.map { it.title }.toSet()
        }
    }
}
