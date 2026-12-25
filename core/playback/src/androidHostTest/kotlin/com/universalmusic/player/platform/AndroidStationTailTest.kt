package com.universalmusic.player.platform

import android.content.Context
import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.FakeStation
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.domain.playback.song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The end of a station's queue with the real engine, controls and ExoPlayer behind the session. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidStationTailTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val exo = ExoPlayer.Builder(context).build()
    private val forwarding = KainosForwardingPlayer(exo, LevellingAudioProcessor())
    private lateinit var engineListener: Player.Listener

    /** Hands the test the engine's listener: Robolectric plays no audio, so Exo never crosses by itself. */
    private val controller = object : ForwardingPlayer(forwarding) {
        override fun addListener(listener: Player.Listener) {
            engineListener = listener
            super.addListener(listener)
        }
    }
    private val engine = AndroidPlaybackEngine(
        context,
        SpotifyPlaybackController(play = {}, pause = {}, resume = {}, seekTo = {}),
    ) { controller }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session = PlayerSession(
        engine, DefaultSourceResolver(), scope,
        prepareTrack = ::asFile,
        confineTo = Dispatchers.Main.immediate,
        workContext = Dispatchers.Default,
    )
    private val station = FakeStation()

    init {
        AndroidMediaControls.attachPlayer(forwarding)
        AndroidMediaControls.bind(session, scope) { false }
        idleMain()
    }

    @After fun release() {
        AndroidMediaControls.unbind()
        AndroidMediaControls.attachPlayer(null)
        scope.cancel()
        idleMain()
        exo.release()
    }

    private fun asFile(track: Track) = track.copy(sources = track.sources.map {
        it.copy(provider = ProviderId.LOCAL, handle = PlaybackHandle.Url("content://media/${track.title}.flac"))
    })

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "never: $what; ${session.nowPlaying.value}" }
            idleMain()
            Thread.sleep(2)
        }
        idleMain()
    }

    private fun exoItems() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).localConfiguration?.uri.toString() }
    private fun title() = session.nowPlaying.value.track?.title
    private fun canPressNext() = forwarding.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT) &&
        forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)

    private fun startSeed() {
        session.play(listOf(song("seed")), continuation = station)
        await("the seed is loaded") { exoItems().firstOrNull() == "content://media/seed.flac" && station.requests.isNotEmpty() }
    }

    @Test fun nextStaysOnTheNotificationAtTheTailAndAsksTheStation() {
        station.fail()
        startSeed()
        await("Next is offered with nothing queued") { canPressNext() }

        val batch = station.answer()
        forwarding.seekToNext()
        await("the station is asked again") { station.requests.size == 2 }
        assertEquals("seed", title())
        assertTrue(canPressNext())

        batch.complete(listOf(song("a")))
        await("the answer starts") { exoItems().firstOrNull() == "content://media/a.flac" }
        assertEquals("a", title())
    }

    @Test fun nextLeavesTheNotificationWhenTheStationIsFinished() {
        val batch = station.answer()
        startSeed()
        await("Next is offered") { canPressNext() }
        batch.complete(emptyList())
        await("the station ends without a queue change") { session.station.value == null }
        await("Next is withdrawn") { !canPressNext() }
    }

    @Test fun exoCrossingIntoARemovedSuccessorIsSilencedUntilTheStationAnswers() {
        station.answer("a", "b", "c")
        startSeed()
        await("a is queued behind the seed") { exoItems().size == 2 }
        val removed = exo.getMediaItemAt(1)

        val fresh = station.answer()
        session.refreshStation()
        // Exo had moved on before the removal reached it through the engine's queue.
        exo.playWhenReady = true
        engineListener.onMediaItemTransition(removed, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        await("Exo is paused") { !exo.playWhenReady }
        assertEquals("seed", title())
        assertTrue(session.nowPlaying.value.buffering)
        assertNotEquals(EngineStatus.PLAYING, engine.state.value.status)

        fresh.complete(listOf(song("d")))
        await("the new answer starts") { exoItems().firstOrNull() == "content://media/d.flac" }
        assertEquals("d", title())
        assertTrue(exo.playWhenReady)
    }

    @Test fun anOutageAtTheEndKeepsTheNotificationsPlayAndNextWithoutHoldingAWakeLock() {
        station.fail(times = 2)
        startSeed()
        await("the seed is current") { session.nowPlaying.value.resolved != null && !engine.state.value.status.let { it == EngineStatus.IDLE } }
        await("completion is armed") { exo.playWhenReady }
        repeat(20) { idleMain(); Thread.sleep(2) }
        engineListener.onPlaybackStateChanged(Player.STATE_ENDED)
        await("playback has stopped") { station.requests.size == 2 && !session.nowPlaying.value.buffering }

        assertFalse(exo.playWhenReady)
        assertEquals("Exo keeps its item, so the notification stays", listOf("content://media/seed.flac"), exoItems())
        assertEquals(EngineStatus.PAUSED, engine.state.value.status)
        assertTrue(canPressNext())

        station.answer("a")
        forwarding.play()
        await("Play on the notification goes on with the station") { exoItems().firstOrNull() == "content://media/a.flac" }
        assertEquals("a", title())
    }
}
