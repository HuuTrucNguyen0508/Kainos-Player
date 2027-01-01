package com.universalmusic.player.platform

import android.content.Context
import android.media.AudioFormat
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.test.core.app.ApplicationProvider
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.AudioOutputFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Between queue entries the retained Exo item must survive, even when the entry in between
 * never started. Clearing it takes Exo to IDLE, Media3 drops the foreground service, and
 * HyperOS refuses to promote it again for the next start (phone traces 2026-11-03..09).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPlaybackEngineTransitionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val exo = ExoPlayer.Builder(context).build()
    private val forwarding = KainosForwardingPlayer(exo, LevellingAudioProcessor())
    private val spotify = SpotifyPlaybackController(
        play = { error("Unable to resolve host \"api.spotify.com\"") },
        pause = {},
        resume = {},
        seekTo = {},
    )
    private val engine = AndroidPlaybackEngine(context, spotify) { forwarding }

    init {
        AndroidMediaControls.attachPlayer(forwarding)
        idleMain()
    }

    @After fun release() {
        AndroidMediaControls.attachPlayer(null)
        idleMain()
        exo.release()
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs a suspending engine call off Main while the test thread pumps the main looper. */
    private fun drive(block: suspend () -> Unit): Result<Unit> {
        val call = CoroutineScope(Dispatchers.Default).async { runCatching { block() } }
        val deadline = System.currentTimeMillis() + 10_000
        while (!call.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "engine call did not finish" }
            idleMain()
            Thread.sleep(2)
        }
        idleMain()
        return call.getCompleted()
    }

    private fun playUrl(name: String, generation: Long) =
        drive { engine.play(PlaybackHandle.Url("content://media/$name.flac"), null, generation) }.getOrThrow()

    private fun transition() {
        engine.stopForTransition()
        idleMain()
    }

    private fun retainedItem() = exo.currentMediaItem?.localConfiguration?.uri?.toString()

    private val stereo = AudioSink.AudioTrackConfig(C.ENCODING_PCM_16BIT, 48_000, AudioFormat.CHANNEL_OUT_STEREO, false, false, 4096)

    @Test fun outputTracksTheLiveAudioTrackAcrossDelayedReleaseAndRouteChange() {
        playUrl("first", 1)
        val output = forwarding.audioOutput
        val item = MediaItem.fromBundle(requireNotNull(exo.currentMediaItem).toBundle())
        assertNull(engine.state.value.outputFormat)
        output.initialized(item, stereo)
        assertEquals(AudioOutputFormat("AudioTrack", 48_000, "16-bit PCM", 2), engine.state.value.outputFormat)
        val surround = AudioSink.AudioTrackConfig(C.ENCODING_PCM_FLOAT, 96_000, AudioFormat.CHANNEL_OUT_5POINT1, false, false, 4096)
        output.initialized(item, surround)
        output.released()
        assertEquals(AudioOutputFormat("AudioTrack", 96_000, "32-bit float PCM", 6), engine.state.value.outputFormat)
        output.released()
        assertNull(engine.state.value.outputFormat)
        output.initialized(item, stereo)
        output.initialized(null, surround)
        assertNull(engine.state.value.outputFormat)
    }

    @Test fun sameUrlReplayRejectsAnOldAttemptAndStopsReportingOnTransition() {
        playUrl("song", 5)
        val output = forwarding.audioOutput
        val old = exo.currentMediaItem
        output.initialized(old, stereo)
        transition()
        assertNull(engine.state.value.outputFormat)
        playUrl("song", 6)
        output.initialized(old, stereo)
        assertEquals(6L, engine.state.value.playGeneration)
        assertNull(engine.state.value.outputFormat)
        val unknown = AudioSink.AudioTrackConfig(C.ENCODING_INVALID, 44_100, AudioFormat.CHANNEL_OUT_DEFAULT, false, false, 4096)
        output.initialized(exo.currentMediaItem, unknown)
        assertEquals(AudioOutputFormat("AudioTrack", 44_100, null, null), engine.state.value.outputFormat)
        engine.stop()
        output.initialized(exo.currentMediaItem, stereo)
        assertNull(engine.state.value.outputFormat)
    }

    @Test fun anEntryThatFailedToResolveDoesNotClearTheRetainedItemOnTheNextSkip() {
        playUrl("first", 1)
        transition()
        // The next entry's file is missing: the session never reaches engine.play and skips again.
        transition()
        assertEquals("content://media/first.flac", retainedItem())
        assertNotEquals("Exo stays out of IDLE between queue entries", Player.STATE_IDLE, exo.playbackState)
        assertEquals(false, exo.playWhenReady)
        playUrl("third", 3)
        assertEquals("content://media/third.flac", retainedItem())
        assertTrue(exo.playWhenReady)
    }

    @Test fun aFailedSpotifyStartDoesNotClearTheRetainedItemOnTheNextSkip() {
        playUrl("first", 1)
        transition()
        val failed = drive { engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "spotify:track:x", 200_000), null, 2) }
        assertTrue(failed.isFailure)
        transition()
        transition()
        assertEquals(1, exo.mediaItemCount)
        assertNotEquals(Player.STATE_IDLE, exo.playbackState)
    }

    @Test fun controllerPlayCannotReviveAnItemRetainedAcrossFailedEntries() {
        playUrl("first", 1)
        transition()
        transition()
        forwarding.playWhenReady = false
        assertEquals(false, exo.playWhenReady)
        forwarding.play()
        assertEquals(false, exo.playWhenReady)
        forwarding.playWhenReady = true
        assertEquals(false, exo.playWhenReady)
        // The engine knows the next URL before MediaController has delivered setMediaItem.
        forwarding.expectTransitionMedia("content://media/third.flac")
        forwarding.play()
        assertEquals(false, exo.playWhenReady)
        forwarding.playWhenReady = true
        assertEquals(false, exo.playWhenReady)
        playUrl("third", 3)
        assertTrue(exo.playWhenReady)
    }

    @Test fun playResumesAfterAGaplessCrossingIntoTheNextItem() {
        // Phone trace 2026-11-13: after a pause on a track reached gaplessly, every Play was
        // routed back to the session and Exo stayed paused with no sound.
        playUrl("first", 1)
        transition()
        playUrl("second", 2)
        exo.addMediaItem(MediaItem.fromUri("content://media/third.flac"))
        exo.seekTo(1, 0)
        idleMain()
        assertEquals("content://media/third.flac", retainedItem())
        forwarding.pause()
        assertEquals(false, exo.playWhenReady)
        forwarding.play()
        assertTrue(exo.playWhenReady)
    }

    @Test fun anExplicitStopStillReleasesTheItem() {
        playUrl("first", 1)
        engine.stop()
        idleMain()
        assertEquals(0, exo.mediaItemCount)
        assertEquals(Player.STATE_IDLE, exo.playbackState)
    }
}
