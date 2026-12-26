package com.universalmusic.player.domain.playback

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.data.session.PersistedQueueItem
import com.universalmusic.player.data.session.SessionSnapshot
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** The session and the tracker together, as the app wires them. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSessionEndReasonTest {
    @Test
    fun aSongThatPlaysOutIsFinished() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        rig.finishSong()
        assertEquals(listOf("a" to EndReason.FINISHED), rig.ends())
        rig.finishSong()
        assertEquals(listOf("a" to EndReason.FINISHED, "b" to EndReason.FINISHED), rig.ends(), "the last entry too")
    }

    @Test
    fun aSongWithoutAKnownLengthCanStillFinish() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        rig.engine.state.value = rig.engine.state.value.copy(durationMs = null, positionMs = 40_000)
        listen(40_000)
        rig.engine.state.value = rig.engine.state.value.copy(status = EngineStatus.ENDED)
        runCurrent()
        assertEquals(listOf("a" to EndReason.FINISHED), rig.ends())
    }

    @Test
    fun nextIsASkipEvenAfterASeekToTheEnd() = runTest {
        val rig = rig()
        rig.playing("a", "b", "c")
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        listen(5_000)
        rig.session.seekTo(199_000)
        // Android reports buffering during a seek.
        rig.engine.state.value = rig.engine.state.value.copy(status = EngineStatus.BUFFERING)
        runCurrent()
        rig.engine.state.value = rig.engine.state.value.copy(status = EngineStatus.PLAYING)
        runCurrent()
        rig.session.skipToNext()
        runCurrent()
        assertEquals(listOf("a" to EndReason.SKIPPED, "b" to EndReason.SKIPPED), rig.ends())
    }

    @Test
    fun previousAndPickingSomethingElseAreNotSkips() = runTest {
        val rig = rig()
        rig.playing("a", "b", "c")
        listen(10_000)
        rig.session.playQueueIndex(1)
        runCurrent()
        listen(2_000)
        rig.session.skipToPrevious()
        runCurrent()
        listen(10_000)
        rig.session.play(song("other"))
        runCurrent()
        listen(10_000)
        rig.session.loadPaused(listOf(song("rewind")))
        runCurrent()
        assertEquals(
            listOf("a" to EndReason.REPLACED, "b" to EndReason.WENT_BACK, "a" to EndReason.REPLACED, "other" to EndReason.REPLACED),
            rig.ends(),
        )
    }

    @Test
    fun aBrokenStreamIsAFailure() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        listen(10_000)
        rig.engine.state.value = rig.engine.state.value.copy(status = EngineStatus.FAILED, error = "broken stream")
        runCurrent()
        assertEquals("b", rig.session.nowPlaying.value.track?.title)
        assertEquals(listOf("a" to EndReason.FAILED), rig.ends())
    }

    @Test
    fun aSongThatNeverSoundedDoesNotRewriteHowTheOneBeforeEnded() = runTest {
        val rig = rig()
        rig.session.play(listOf(song("a"), song("dead").copy(sources = emptyList()), song("c")))
        runCurrent()
        listen(10_000)
        // The tracker only sees the state once both moves are over.
        rig.session.skipToNext()
        runCurrent()
        assertEquals("c", rig.session.nowPlaying.value.track?.title)
        assertEquals("a" to EndReason.SKIPPED, rig.ends().single())
        assertEquals(EndReason.SKIPPED, rig.session.nowPlaying.value.ended?.reason)
    }

    @Test
    fun clearingTheQueueStopsTheSong() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        listen(10_000)
        rig.session.clearQueue()
        runCurrent()
        assertEquals(listOf("a" to EndReason.STOPPED), rig.ends())
    }

    @Test
    fun stopEndsTheListenUnlessTheSongIsTakenUpAgain() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        listen(10_000)
        rig.session.stopTransport()
        runCurrent()
        assertEquals(emptyList(), rig.ends())
        rig.session.playTransport()
        runCurrent()
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        assertEquals(EndReason.SKIPPED, rig.events.single().endReason)
        assertEquals(20_000, rig.events.single().listenedMs, "one listen, not two")

        listen(10_000)
        rig.session.stopTransport()
        rig.session.play(song("later"))
        runCurrent()
        assertEquals("b" to EndReason.STOPPED, rig.ends().last())
    }

    @Test
    fun aPauseAndASleepTimerPauseAreNotEnds() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        listen(10_000)
        rig.session.pauseForSleepTimer()
        runCurrent()
        listen(3_600_000)
        assertEquals(emptyList(), rig.ends())
        rig.session.playTransport()
        runCurrent()
        rig.finishSong()
        assertEquals(listOf("a" to EndReason.FINISHED), rig.ends())
    }

    @Test
    fun aSleepTimerThatHoldsTheQueueAtTheEndOfASongStillFinishesIt() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        rig.session.setNaturalCompletionGate { true }
        rig.finishSong()
        assertEquals("a", rig.session.nowPlaying.value.track?.title)
        assertEquals(listOf("a" to EndReason.FINISHED), rig.ends())
    }

    @Test
    fun repeatOneFinishesTheSameSongEachTimeRound() = runTest {
        val rig = rig()
        rig.playing("a", "b")
        rig.session.setRepeat(RepeatMode.ONE)
        rig.finishSong()
        rig.finishSong()
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        assertEquals(listOf("a" to EndReason.FINISHED, "a" to EndReason.FINISHED, "a" to EndReason.SKIPPED), rig.ends())
    }

    @Test
    fun aGaplessCrossingFinishesTheSongBeforeIt() = runTest {
        val rig = rig(gapless = true)
        rig.playing("a", "b")
        listen(200_000)
        rig.engine.position(199_900)
        runCurrent()
        rig.engine.cross(checkNotNull(rig.engine.prepared))
        runCurrent()
        assertEquals("b", rig.session.nowPlaying.value.track?.title)
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        assertEquals(listOf("a" to EndReason.FINISHED, "b" to EndReason.SKIPPED), rig.ends())
    }

    @Test
    fun nextAtTheTailIsASkipOnceTheStationAnswers() = runTest {
        val rig = rig()
        val station = FakeStation()
        val batch = station.answer()
        rig.session.play(listOf(song("seed")), continuation = station)
        runCurrent()
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        assertEquals(emptyList(), rig.ends(), "it plays on while the station is asked")
        batch.complete(listOf(song("a")))
        runCurrent()
        assertEquals(listOf("seed" to EndReason.SKIPPED), rig.ends())
    }

    @Test
    fun aNextTheStationCouldNotAnswerIsForgottenWhenTheSongPlaysOut() = runTest {
        val rig = rig()
        val station = FakeStation()
        station.fail(times = 3)
        rig.session.play(listOf(song("seed")), continuation = station)
        runCurrent()
        rig.session.skipToNext()
        runCurrent()
        rig.finishSong()
        assertEquals(listOf("seed" to EndReason.FINISHED), rig.ends())
    }

    @Test
    fun aRestoredSongThatNeverPlayedEndsNothing() = runTest {
        val rig = rig()
        rig.session.restorePaused(SessionSnapshot(items = listOf("a", "b").map { PersistedQueueItem("q-$it", song(it).toPersisted(0)) }, positionMs = 50_000))
        rig.session.skipToNext()
        runCurrent()
        assertEquals(null, rig.session.nowPlaying.value.ended)
        listen(10_000)
        rig.session.skipToNext()
        runCurrent()
        assertEquals(listOf("b" to EndReason.SKIPPED), rig.ends())
    }

    private class Rig(private val scope: TestScope, val session: PlayerSession, val engine: StationEngine) {
        val events = mutableListOf<PlayEvent>()
        fun ends() = events.map { it.track.title to it.endReason }

        fun playing(vararg titles: String) {
            session.play(titles.map(::song))
            scope.runCurrent()
        }

        fun finishSong() {
            scope.listen(200_000)
            engine.emitEnded()
            scope.runCurrent()
        }
    }

    private fun TestScope.rig(gapless: Boolean = false): Rig {
        val engine = StationEngine(supportsGapless = gapless)
        val asFile: (Track) -> Track = { track ->
            track.copy(sources = track.sources.map { it.copy(provider = ProviderId.LOCAL, handle = PlaybackHandle.Url("/${track.title}.flac")) })
        }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope, prepareTrack = if (gapless) asFile else { t -> t })
        val rig = Rig(this, session, engine)
        val tracker = ListenTracker { testScheduler.currentTime }
        backgroundScope.launch { session.nowPlaying.collect { state -> tracker.observe(state)?.let(rig.events::add) } }
        runCurrent()
        return rig
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.listen(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
}
