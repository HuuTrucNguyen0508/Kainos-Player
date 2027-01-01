package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.playback.AudioOutputFormat
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.PreparedPlayback
import com.universalmusic.player.domain.playback.SpotifyObservedPlayback
import com.universalmusic.player.domain.model.ProviderId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPlaybackEngineTest {
    @Test fun streamReportsOnlyLiveMpvOutputAndSurvivesObserverLoss() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        fun change(data: String) = """{"event":"property-change","name":"audio-out-params","data":$data}"""
        val stereo = change("""{"samplerate":48000,"format":"float","channel-count":2}""")
        try {
            engine.play(PlaybackHandle.Url("https://example.test/stream", durationMs = 60_000), null, 2)
            val events = runtime.events
            assertNull(engine.state.value.outputFormat)
            events.put(stereo)
            withTimeout(2_000) { engine.state.first { it.outputFormat == AudioOutputFormat("mpv", 48000, "float", 2) } }
            events.put(change("""{"samplerate":0,"format":"s16","channel-count":-1}"""))
            withTimeout(2_000) { engine.state.first { it.outputFormat == AudioOutputFormat("mpv", null, "s16", null) } }
            events.put("""{"event":"property-change","name":"audio-out-params"}""")
            withTimeout(2_000) { engine.state.first { it.outputFormat == null } }
            events.put(stereo)
            withTimeout(2_000) { engine.state.first { it.outputFormat != null } }
            events.put("closed")
            val state = withTimeout(2_000) { engine.state.first { it.outputFormat == null } }
            assertEquals(EngineStatus.PLAYING, state.status)
            assertEquals(2, state.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test fun replacingMpvWithSpotifyClearsOutputAndIgnoresALateReport() = runBlocking {
        val backend = FakeDesktopPlaybackRuntime().apply { supportsEvents = true }
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val report = """{"event":"property-change","name":"audio-out-params","data":{"samplerate":96000}}"""
        val runtime = object : DesktopPlaybackRuntime by backend {
            override fun openEvents(socket: Path) = object : MpvEventStream {
                private var reads = 0

                // Simulate a buffered event that completes its read after the socket was closed.
                override fun readLine(): String? = when (reads++) {
                    0 -> report
                    1 -> if (release.await(5, TimeUnit.SECONDS)) report else null
                    else -> null
                }

                override fun close() {
                    if (release.count == 0L) finished.countDown()
                }
            }
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.play(PlaybackHandle.Url("/song.flac"), null, 5)
            withTimeout(2_000) { engine.state.first { it.outputFormat == AudioOutputFormat("mpv", 96000, null, null) } }
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "song", 60_000), null, 6)
            assertNull(engine.state.value.outputFormat)
            release.countDown()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertEquals(6, engine.state.value.playGeneration)
            assertNull(engine.state.value.outputFormat)
        } finally { release.countDown(); engine.stop(); backend.destroyAll() }
    }

    @Test fun seekDiscardsTheFirstOfTwoSuccessorProbes() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val probes = AtomicInteger()
        val runtime = FakeDesktopPlaybackRuntime().apply {
            supportsEvents = true
            sendIpcResult.set(true)
            properties = { _, name -> if (name == "playlist") """[{"id":1,"playing":true}]""" else null }
            compatibility = { _, _ ->
                if (probes.incrementAndGet() == 1) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    completed.countDown()
                }
                true
            }
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback("b", PlaybackHandle.Url("/b.flac"), null, 1))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            engine.seekTo(12_000)
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append-play") }) delay(5) }
            assertEquals(2, probes.get())
            release.countDown()
            assertTrue(completed.await(2, TimeUnit.SECONDS))
            // Let the stale result re-enter the FIFO, then flush it with a transport command.
            delay(100)
            engine.pause()
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("pause") && it.contains("true") }) delay(5) }
            assertEquals(1, runtime.sentIpc.count { it.contains("append-play") })
        } finally { release.countDown(); engine.stop(); runtime.destroyAll() }
    }

    @Test fun pauseReachesMpvWhileCompatibilityProbeIsBlocked() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runtime = FakeDesktopPlaybackRuntime().apply {
            supportsEvents = true
            sendIpcResult.set(true)
            compatibility = { _, _ -> entered.countDown(); release.await(5, TimeUnit.SECONDS); true }
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback("b", PlaybackHandle.Url("/b.flac"), null, 1))
            assertTrue(entered.await(2, TimeUnit.SECONDS), "probe did not start")
            engine.pause()
            withTimeout(500) { while (runtime.sentIpc.none { it.contains("set_property") && it.contains("pause") && it.contains("true") }) delay(5) }
        } finally { release.countDown(); engine.stop(); runtime.destroyAll() }
    }

    @Test fun changingTheQueuedCurveKeepsASuccessorReadyAndReusesItsProbes() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply {
            supportsEvents = true
            sendIpcResult.set(true)
            properties = { _, name ->
                when {
                    name != "playlist" -> null
                    sentIpc.any { it.contains("playlist-move") } -> """[{"id":1,"playing":true},{"id":3},{"id":2}]"""
                    else -> """[{"id":1,"playing":true},{"id":2}]"""
                }
            }
        }
        val curves = ConcurrentHashMap<String, EqCurve>()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime, equalizer = EqualizerLookup(curves::get))
        try {
            engine.configureEqualizer(true)
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), AudioQuality(QualityTier.LOSSLESS, sampleRateHz = 44_100), 1)
            engine.prepareNext(PreparedPlayback("b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append-play") } < 1) delay(5) }
            val initial = runtime.sentIpc.size

            curves["/b.flac"] = EqCurve.Flat.withBand(5, -6.0)
            engine.refreshEqualizer()
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append-play") } < 2) delay(5) }

            val refresh = runtime.sentIpc.drop(initial)
            assertTrue(refresh.none { it.contains("playlist-clear") }, "The waiting successor must stay queued while the new filter is installed")
            assertEquals(1, runtime.durationProbes.count { it == "/b.flac" })
            assertEquals(1, runtime.replayGainProbes.count { it == "/b.flac" })
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("playlist-remove") }) delay(5) }
            assertTrue(runtime.sentIpc.last { it.contains("playlist-remove") }.endsWith("""["playlist-remove",2]"""))
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test fun aSuccessorSelectedDuringAnEqUpdateKeepsPlaying() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply {
            supportsEvents = true
            sendIpcResult.set(true)
            properties = { _, name ->
                when {
                    name != "playlist" -> null
                    sentIpc.any { it.contains("playlist-move") } -> """[{"id":1},{"id":3},{"id":2,"current":true,"playing":true}]"""
                    else -> """[{"id":1,"playing":true},{"id":2}]"""
                }
            }
        }
        val curves = ConcurrentHashMap<String, EqCurve>()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime, equalizer = EqualizerLookup(curves::get))
        try {
            engine.configureEqualizer(true)
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), AudioQuality(QualityTier.LOSSLESS, sampleRateHz = 44_100), 1)
            engine.prepareNext(PreparedPlayback("b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append-play") }) delay(5) }

            curves["/b.flac"] = EqCurve.Flat.withBand(5, -6.0)
            engine.refreshEqualizer()

            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("g=-6.0") && it.contains("""["af","add",""") }) delay(5) }
            val removal = runtime.sentIpc.single { it.contains("playlist-remove") }
            assertTrue(removal.endsWith("""["playlist-remove",1]"""), "Only the unused replacement should be removed")
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun aStreamWithAKnownDurationStartsWithoutAnyProbe() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        val stream = "https://rr1---sn.googlevideo.com/videoplayback?id=1"
        try {
            engine.play(PlaybackHandle.Url(stream, durationMs = 213_000), null, 1)
            assertEquals(stream, runtime.commands.single().last())
            assertTrue("--audio-client-name=Kainos Player" in runtime.commands.single(), "PipeWire/pavucontrol show the app, not \"mpv\"")
            assertTrue("--no-config" in runtime.commands.single(), "The user's mpv.conf and scripts stay out of the app's player")
            assertEquals(emptyList(), runtime.durationProbes, "ffprobe on a stream URL held mpv back up to 5 s")
            assertEquals(emptyList(), runtime.replayGainProbes)
            assertEquals(213_000, engine.state.value.durationMs)

            engine.play(PlaybackHandle.Url("/music/a.flac", durationMs = 61_000), null, 2)
            assertEquals(listOf("/music/a.flac"), runtime.durationProbes, "A local file's own duration still wins")
            assertEquals(listOf("/music/a.flac"), runtime.replayGainProbes)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun outgoingFailureCancelsPendingSuccessorPublication() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            val queried = AtomicBoolean(false)
            runtime.properties = { _, name -> if (name == "audio-pts") { queried.set(true); "-0.4" } else null }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            withTimeout(2_000) { while (!queried.get()) delay(10) }
            runtime.events.put("""{"event":"end-file","reason":"error","playlist_entry_id":1}""")
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
            runtime.properties = { _, name -> if (name == "audio-pts") "0" else null }
            delay(100)
            assertEquals(EngineStatus.FAILED, engine.state.value.status)
            assertNull(engine.state.value.seamlessItemId)
            assertEquals(1, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun editingSuccessorDuringOutputWaitCannotPublishOldSuccessor() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            val queried = AtomicBoolean(false)
            runtime.properties = { _, name -> if (name == "audio-pts") { queried.set(true); "-0.4" } else null }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            withTimeout(2_000) { while (!queried.get()) delay(10) }
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "c", PlaybackHandle.Url("/c.flac"), null, 1))
            runtime.properties = { _, name -> if (name == "audio-pts") "0" else null }
            delay(100)
            assertNull(engine.state.value.seamlessItemId)
            assertEquals(1, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun unavailableClockWithoutDrainFallsBackWithoutClaimingSuccessor() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"start-file","playlist_entry_id":1}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            delay(100)
            assertEquals(1, engine.state.value.playGeneration, "Missing clock is not a boundary")
            withTimeout(4_000) { while (engine.state.value.status != EngineStatus.ENDED) delay(10) }
            assertEquals(1, engine.state.value.playGeneration)
            assertNull(engine.state.value.seamlessItemId)
            assertEquals(EngineStatus.ENDED, engine.state.value.status)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun unavailableOutputClockWaitsForDrainAndNeverStallsForever() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"start-file","playlist_entry_id":1}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            delay(100)
            assertEquals(1, engine.state.value.playGeneration, "Missing clock is not a boundary")
            runtime.events.put("""{"event":"end-file","reason":"eof","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"idle"}""")
            withTimeout(3_000) { while (engine.state.value.playGeneration != 2L) delay(10) }
            assertEquals("b", engine.state.value.seamlessItemId)
            assertEquals(EngineStatus.ENDED, engine.state.value.status)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun decoderErrorAfterLoadedIsTerminalFailure() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"start-file","playlist_entry_id":1}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"end-file","reason":"error","playlist_entry_id":1}""")
            withTimeout(2_000) { while (engine.state.value.status == EngineStatus.PLAYING) delay(10) }
            assertEquals(EngineStatus.FAILED, engine.state.value.status)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun queuedSeekCannotLandOnDecodedSuccessor() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            val gate = runtime.blockNextIpc { it.contains("volume") }
            engine.setVolume(0.5f)
            assertTrue(gate.entered.await(2, TimeUnit.SECONDS))
            engine.seekTo(400)
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            gate.release.countDown()
            withTimeout(2_000) { while (runtime.commands.size < 2 && runtime.sentIpc.none { it.contains("time-pos") }) delay(10) }
            assertTrue(runtime.sentIpc.none { it.contains("time-pos") }, "A seek must not reach B")
            assertEquals(2, runtime.commands.size)
            assertEquals(1, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun delayedLoadedEventCannotIdentifyReplacedSuccessor() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/a.flac"), null, 1)
            runtime.events.put("""{"event":"start-file","playlist_entry_id":1}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "b", PlaybackHandle.Url("/b.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("/b.flac") }) delay(10) }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "c", PlaybackHandle.Url("/c.flac"), null, 1))
            runtime.properties = { _, name -> if (name == "audio-pts") "0" else null }
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            delay(200)
            assertNull(engine.state.value.seamlessItemId, "B must never be published as C")
            assertEquals(1, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun pausedPlayerDyingDuringSetupFailsInsteadOfBufferingForever() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.pause()
            runtime.destroyAll()
            withTimeout(2_000) { while (runtime.liveUrls().isNotEmpty()) delay(10) }
            delay(50)
            val load = runtime.blockNextIpc { it.contains("loadfile") }
            engine.seekTo(5_000)
            assertTrue(load.entered.await(2, TimeUnit.SECONDS))
            runtime.sendIpcResult.set(false)
            runtime.destroyAll()
            load.release.countDown()
            withTimeout(8_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
            assertEquals("Player process failed", engine.state.value.error)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun pausedPlayerDyingBeforeItsWatcherNoticesStaysFailed() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        val watcher = CountDownLatch(1)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.pause()
            runtime.destroyAll()
            withTimeout(2_000) { while (runtime.liveUrls().isNotEmpty()) delay(10) }
            delay(50)
            val load = runtime.blockNextIpc { it.contains("loadfile") }
            engine.seekTo(5_000)
            assertTrue(load.entered.await(2, TimeUnit.SECONDS))
            runtime.holdProcessWatcher = watcher
            runtime.sendIpcResult.set(false)
            runtime.destroyAll()
            load.release.countDown()
            withTimeout(8_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
            delay(200)
            watcher.countDown()
            delay(100)
            assertEquals(EngineStatus.FAILED, engine.state.value.status)
        } finally { watcher.countDown(); engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun gaplessSwitchPreservesProcessAndRejectsOldEventsAfterRestart() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 10)
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"property-change","name":"audio-out-params","data":{"format":"floatp"}}""")
            withTimeout(2_000) { engine.state.first { it.outputFormat?.format == "floatp" } }
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "second", PlaybackHandle.Url("/second.flac"), null, 10))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            val outputCrossed = AtomicBoolean(false)
            runtime.properties = { _, name -> if (name == "audio-pts") if (outputCrossed.get()) "0" else "-0.25" else null }
            runtime.events.put("""{"event":"end-file","reason":"eof"}""")
            runtime.events.put("""{"event":"start-file","playlist_entry_id":2}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            delay(50)
            assertEquals(10, engine.state.value.playGeneration, "Do not publish decoded lookahead as audible playback")
            outputCrossed.set(true)
            withTimeout(2_000) { while (engine.state.value.playGeneration != 11L) delay(10) }
            assertEquals("second", engine.state.value.seamlessItemId)
            assertEquals("floatp", engine.state.value.outputFormat?.format)
            assertEquals(0, engine.state.value.positionMs)
            assertEquals(60_000, engine.state.value.durationMs)
            assertEquals(1, runtime.commands.size)
            // The fake has no playlist snapshot, so this seek reloads the file.
            val replacementProbe = runtime.blockProbe("/second.flac")
            try {
                engine.pause()
                engine.seekTo(12_000)
                assertTrue(replacementProbe.entered.await(2, TimeUnit.SECONDS))
                assertEquals(EngineStatus.BUFFERING, engine.state.value.status)
                assertNull(engine.state.value.outputFormat)
                engine.resume()
                engine.setVolume(0.4f)
            } finally {
                replacementProbe.release.countDown()
            }
            withTimeout(2_000) {
                while (engine.state.value.status != EngineStatus.PLAYING ||
                    runtime.sentIpc.none { it.contains("volume\",40") }
                ) delay(10)
            }
            runtime.destroyAll()
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
            assertTrue(requireNotNull(engine.state.value.retryAtPositionMs) >= 12_000)
            engine.play(PlaybackHandle.Url("/second.flac", startPositionMs = 12_000), null, 12)
            assertEquals(3, runtime.commands.size)
            assertEquals(12, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun pausedGaplessSeekKeepsProcessVolumeAndRebindsSuccessor() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            delay(50)
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "next", PlaybackHandle.Url("/next.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            runtime.properties = { _, name -> if (name == "playlist")
                """[{"id":1,"playing":true},{"id":2}]""" else null }
            engine.setVolume(0.4f)
            engine.pause()
            engine.seekTo(12_000)
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append") } < 2) delay(10) }
            assertEquals(1, runtime.commands.size)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
            assertEquals(12_000, engine.state.value.positionMs)
            val remove = runtime.sentIpc.indexOfFirst { it.contains("playlist-remove") }
            val seek = runtime.sentIpc.indexOfFirst { it.contains("time-pos") }
            assertTrue(remove >= 0 && seek > remove)
            assertTrue(runtime.sentIpc.any { it.contains("volume\",40") })
            runtime.properties = { _, name -> if (name == "audio-pts") "0" else null }
            engine.resume()
            runtime.events.put("""{"event":"start-file","playlist_entry_id":3}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            withTimeout(2_000) { while (engine.state.value.seamlessItemId != "next") delay(10) }
            assertEquals(2, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun crashRetryRestoresSuccessorWithTheNewGeneration() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "next", PlaybackHandle.Url("/next.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            runtime.destroyAll()
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
            engine.play(PlaybackHandle.Url("/first.flac", startPositionMs = 500), null, 2)
            runtime.events.put("""{"event":"file-loaded"}""")
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append") } < 2) delay(10) }
            runtime.properties = { _, name -> if (name == "audio-pts") "0" else null }
            runtime.events.put("""{"event":"start-file","playlist_entry_id":4}""")
            runtime.events.put("""{"event":"file-loaded"}""")
            runtime.events.put("""{"event":"playback-restart"}""")
            withTimeout(2_000) { while (engine.state.value.seamlessItemId != "next") delay(10) }
            assertEquals(3, engine.state.value.playGeneration)
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun pausedProcessDeathRestoresSuccessorAfterResume() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "next", PlaybackHandle.Url("/next.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            engine.pause()
            runtime.destroyAll()
            delay(50)
            engine.resume()
            withTimeout(2_000) { while (runtime.commands.size < 2 || engine.state.value.status != EngineStatus.PLAYING) delay(10) }
            runtime.events.put("""{"event":"file-loaded"}""")
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append") } < 2) delay(10) }
            engine.prepareNext(null)
            runtime.events.put("""{"event":"end-file","reason":"eof"}""")
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.ENDED) delay(10) }
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun missingQueuedFileEndsCurrentNormallyAndInitialFailureIsTerminal() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime().apply { supportsEvents = true; sendIpcResult.set(true) }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.configureGapless(true)
            engine.play(PlaybackHandle.Url("/first.flac"), null, 1)
            runtime.events.put("""{"event":"file-loaded"}""")
            delay(50)
            engine.prepareNext(com.universalmusic.player.domain.playback.PreparedPlayback(
                "missing", PlaybackHandle.Url("/missing.flac"), null, 1))
            withTimeout(2_000) { while (runtime.sentIpc.none { it.contains("append") }) delay(10) }
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            runtime.properties = { _, name -> if (name == "time-pos") "59.9" else null }
            engine.seekTo(59_900)
            withTimeout(2_000) { while (runtime.commands.size < 2 || engine.state.value.status != EngineStatus.PLAYING) delay(10) }
            runtime.events.put("""{"event":"file-loaded"}""")
            withTimeout(2_000) { while (runtime.sentIpc.count { it.contains("append") } < 2) delay(10) }
            runtime.events.put("""{"event":"end-file","reason":"eof"}""")
            runtime.events.put("""{"event":"end-file","reason":"error"}""")
            delay(30)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status, "Drain the outgoing audio before ending")
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.ENDED) delay(10) }
            assertEquals(1, engine.state.value.playGeneration)
            engine.play(PlaybackHandle.Url("/missing.flac"), null, 2)
            runtime.events.put("""{"event":"end-file","reason":"error"}""")
            withTimeout(2_000) { while (engine.state.value.status != EngineStatus.FAILED) delay(10) }
        } finally { engine.stop(); runtime.destroyAll() }
    }

    @Test
    fun restoredPositionIsAnMpvLaunchArgument() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        try {
            engine.play(PlaybackHandle.Url("song", startPositionMs = 42_042), null)
            assertTrue("--start=42.042" in runtime.commands.single())
        } finally { engine.stop() }
    }

    @Test
    fun spotifyVolumeDebouncesToTheFinalSliderValue() = runBlocking {
        val levels = CopyOnWriteArrayList<Float>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, {}, {}, {}, setVolume = { levels += it }), FakeDesktopPlaybackRuntime())
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            engine.setVolume(0.2f)
            engine.setVolume(0.6f)
            delay(400)
            assertEquals(listOf(0.6f), levels)
        } finally { engine.stop() }
    }

    @Test
    fun prematureCleanExitIsNotNaturalCompletion() {
        assertTrue(mpvEndedEarly(60_000, 180_000))
        assertEquals(false, mpvEndedEarly(176_000, 180_000))
        assertEquals(false, mpvEndedEarly(179_000, 180_000))
        assertEquals(false, mpvEndedEarly(60_000, null))
    }

    @Test
    fun mpvRejectsErrorReplies() {
        assertTrue(mpvCommandSucceeded("""{"error":"success"}"""))
        assertEquals(false, mpvCommandSucceeded("""{"error":"property unavailable"}"""))
        assertEquals(false, mpvCommandSucceeded("""{"data":null}"""))
    }

    @Test
    fun spotifyTransportFailuresDoNotFailTheTrack() = runBlocking {
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { error("offline") }, { error("offline") }, { error("offline") }),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            engine.pause()
            delay(100)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
            engine.resume()
            engine.seekTo(1000)
            delay(100)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
        } finally { engine.stop() }
    }

    @Test
    fun receiverEndAdvancesEvenWhenConnectRewindsTo201Milliseconds() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val engine = spotifyEngine(receiver) {
            SpotifyObservedPlayback(false, 201, "track")
        }
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 177_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 174_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.STOPPED, "track"))
            delay(150)
            assertEquals(EngineStatus.ENDED, engine.state.value.status)
            assertEquals(177_000, engine.state.value.positionMs)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun staleConnectPauseAtZeroCannotFreezeAPlayingReceiver() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val engine = spotifyEngine(receiver) {
            SpotifyObservedPlayback(false, 0, "track")
        }
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 260_588), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 0))
            delay(150)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.STOPPED, "track"))
            withTimeout(1_000) {
                while (engine.state.value.status != EngineStatus.ENDED) kotlinx.coroutines.yield()
            }
        } finally {
            engine.stop()
        }
    }

    @Test
    fun queueWaitsForReceiverStopAndDoesNotPauseTheCompletedReceiver() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController(
                play = { calls += "play:$it" }, pause = { calls += "pause" },
                resume = {}, seekTo = {}, receiverEvents = receiver,
            ),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "one", 100), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "one", 0))
            delay(500)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status, "local clock must not end receiver playback")
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "one"))
            delay(50)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status, "SPIRC has not acknowledged its reset")
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.STOPPED, "one"))
            withTimeout(1_000) {
                while (engine.state.value.status != EngineStatus.ENDED) kotlinx.coroutines.yield()
            }
            engine.stopForTransition()
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "two", 100_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "one"))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.STOPPED, "one"))
            delay(50)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            assertEquals(listOf("play:one", "play:two"), calls)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun receiverEventInvalidatesAConnectSnapshotAlreadyInFlight() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = spotifyEngine(receiver) {
            entered.complete(Unit)
            release.await()
            SpotifyObservedPlayback(false, 0, "track")
        }
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            withTimeout(1_000) { entered.await() }
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 10_000))
            withTimeout(1_000) {
                while (engine.state.value.positionMs < 10_000) kotlinx.coroutines.yield()
            }
            release.complete(Unit)
            delay(100)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            assertTrue(engine.state.value.positionMs >= 10_000)
        } finally {
            release.complete(Unit)
            engine.stop()
        }
    }

    @Test
    fun connectPollingStillControlsPlaybackWhenTheLocalReceiverIsUnavailable() = runBlocking {
        val receiver = FakeSpotifyReceiver().apply { isAvailable = false }
        val engine = spotifyEngine(receiver) { SpotifyObservedPlayback(false, 12_000, "track") }
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            withTimeout(1_000) {
                while (engine.state.value.status != EngineStatus.PAUSED) kotlinx.coroutines.yield()
            }
            assertEquals(12_000, engine.state.value.positionMs)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun localPauseNearTheEndStaysPausedUntilTheReceiverAcknowledgesAndResumes() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val pauseRelease = CompletableDeferred<Unit>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { pauseRelease.await() }, {}, {}, receiverEvents = receiver),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            withTimeout(1_000) {
                while (engine.state.value.positionMs < 179_000) kotlinx.coroutines.yield()
            }
            engine.pause()
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            delay(50)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status, "stale play cannot undo a local pause")
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PAUSED, "track", 179_010))
            delay(50)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status, "a real pause near the end is not completion")
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_010))
            withTimeout(1_000) {
                while (engine.state.value.status != EngineStatus.PLAYING) kotlinx.coroutines.yield()
            }
        } finally {
            pauseRelease.complete(Unit)
            engine.stop()
        }
    }

    @Test
    fun pauseDuringReceiverResetPreventsAdvancingUntilExplicitResume() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { calls += "pause" }, { calls += "resume" }, {}, receiverEvents = receiver),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            withTimeout(1_000) {
                while (engine.state.value.positionMs < 179_000) kotlinx.coroutines.yield()
            }
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            delay(50)
            engine.pause()
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.STOPPED, "track"))
            delay(50)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
            engine.resume()
            assertEquals(EngineStatus.ENDED, engine.state.value.status)
            assertTrue(calls.isEmpty(), "an ended receiver does not need pause/resume commands")
        } finally {
            engine.stop()
        }
    }

    @Test
    fun missingReceiverStopAcknowledgementCannotLeaveTheQueueStuck() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val engine = spotifyEngine(receiver) { null }
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            withTimeout(3_000) {
                while (engine.state.value.status != EngineStatus.ENDED) delay(10)
            }
            assertEquals("Receiver stop acknowledgement timed out", engine.state.value.syncWarning)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun receiverThatNeverStopsIsPausedSoItCannotPlayBehindTheNextLocalTrack() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController(
                play = { calls += "play:$it" }, pause = { calls += "pause" },
                resume = {}, seekTo = {}, receiverEvents = receiver,
            ),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "one", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "one", 179_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "one"))
            withTimeout(3_000) {
                while (engine.state.value.status != EngineStatus.ENDED) delay(10)
            }
            engine.stopForTransition()
            engine.play(PlaybackHandle.Url("next-local-track"), quality = null)
            delay(50)
            assertEquals(listOf("play:one", "pause"), calls)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun receiverRollingIntoItsOwnNextTrackEndsTheTrackAtOnceAndIsPaused() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController(
                play = { calls += "play:$it" }, pause = { calls += "pause" },
                resume = {}, seekTo = {}, receiverEvents = receiver,
            ),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "one", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "one", 179_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "one"))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "connect-next", 0))
            withTimeout(500) {
                while (engine.state.value.status != EngineStatus.ENDED) delay(10)
            }
            assertNull(engine.state.value.syncWarning)
            withTimeout(500) {
                while ("pause" !in calls) delay(10)
            }
            engine.stopForTransition()
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "two", 180_000), null)
            assertEquals(listOf("play:one", "pause", "play:two"), calls)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun foreignTrackBeforeEndOfTrackDoesNotEndThePlayingTrack() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { calls += "pause" }, {}, {}, receiverEvents = receiver),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "one", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "one", 0))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "stale", 0))
            delay(50)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            assertTrue(calls.isEmpty())
        } finally {
            engine.stop()
        }
    }

    @Test
    fun pauseDuringAnUnacknowledgedReceiverEndStillSilencesTheReceiver() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { calls += "pause" }, {}, {}, receiverEvents = receiver),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            delay(50)
            engine.pause()
            withTimeout(3_000) {
                while (calls.isEmpty()) delay(10)
            }
            assertEquals(listOf("pause"), calls)
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun failedPauseAfterAnUnacknowledgedEndStillAdvancesTheQueue() = runBlocking {
        val receiver = FakeSpotifyReceiver()
        val engine = DesktopPlaybackEngine(
            SpotifyPlaybackController({}, { error("no connection") }, {}, {}, receiverEvents = receiver),
            FakeDesktopPlaybackRuntime(),
        )
        try {
            engine.play(PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "track", 180_000), null)
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.PLAYING, "track", 179_000))
            receiver.events.emit(SpotifyReceiverEvent(SpotifyReceiverEvent.Kind.END_OF_TRACK, "track"))
            withTimeout(3_000) {
                while (engine.state.value.status != EngineStatus.ENDED) delay(10)
            }
            delay(50)
            assertEquals(EngineStatus.ENDED, engine.state.value.status)
        } finally {
            engine.stop()
        }
    }

    private fun spotifyEngine(
        receiver: FakeSpotifyReceiver,
        observe: suspend () -> SpotifyObservedPlayback?,
    ) = DesktopPlaybackEngine(
        spotify = SpotifyPlaybackController({}, {}, {}, {}, observe, receiver),
        runtime = FakeDesktopPlaybackRuntime(),
        spotifyObserveIntervalMs = 25,
    )

    @Test
    fun stopIsSentBeforeAFollowingSpotifyPlay() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        val engine = DesktopPlaybackEngine(
            spotify = SpotifyPlaybackController(
                play = { calls += "play:$it" },
                pause = { calls += "pause" },
                resume = {},
                seekTo = {},
            ),
            runtime = FakeDesktopPlaybackRuntime(),
        )

        engine.play(PlaybackHandle.ProviderPlayback(com.universalmusic.player.domain.model.ProviderId.SPOTIFY, "one"), null)
        engine.stop()
        engine.play(PlaybackHandle.ProviderPlayback(com.universalmusic.player.domain.model.ProviderId.SPOTIFY, "two"), null)

        withTimeout(1_000) {
            while (calls.size < 3) kotlinx.coroutines.yield()
        }
        assertEquals(listOf("play:one", "pause", "play:two"), calls)
        engine.stop()
    }

    @Test
    fun newerPlayPreventsAnOlderBlockedStartFromOverlappingIt() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val blocked = runtime.blockProbe("first")
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)

        try {
            val first = async(Dispatchers.Default) {
                engine.play(PlaybackHandle.Url("first"), quality = null)
            }
            assertTrue(blocked.entered.await(1, TimeUnit.SECONDS), "first probe did not start")

            engine.play(PlaybackHandle.Url("second"), quality = null)
            blocked.release.countDown()
            first.await()

            assertTrue(runtime.maximumLiveProcesses.get() <= 1, "two mpv processes overlapped")
            assertEquals(listOf("second"), runtime.liveUrls())
        } finally {
            blocked.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun stopInvalidatesAStartThatIsStillProbing() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val blocked = runtime.blockProbe("blocked")
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)

        try {
            val play = async(Dispatchers.Default) {
                engine.play(PlaybackHandle.Url("blocked"), quality = null)
            }
            assertTrue(blocked.entered.await(1, TimeUnit.SECONDS), "probe did not start")

            engine.stop()
            blocked.release.countDown()
            play.await()

            assertEquals(0, runtime.liveProcessCount.get())
            assertEquals(EngineStatus.IDLE, engine.state.value.status)
        } finally {
            blocked.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun cancellingPlayWhileItProbesCannotLaunchAProcess() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val blocked = runtime.blockProbe("cancelled")
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)

        try {
            val play = async(Dispatchers.Default) {
                engine.play(PlaybackHandle.Url("cancelled"), quality = null)
            }
            assertTrue(blocked.entered.await(1, TimeUnit.SECONDS), "probe did not start")

            play.cancel()
            blocked.release.countDown()
            play.cancelAndJoin()

            assertEquals(0, runtime.liveProcessCount.get())
        } finally {
            blocked.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun pauseInvalidatesAReplacementThatIsStillProbing() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        engine.play(PlaybackHandle.Url("playing"), quality = null)
        val blocked = runtime.blockProbe("replacement")

        try {
            val replacement = async(Dispatchers.Default) {
                engine.play(PlaybackHandle.Url("replacement"), quality = null)
            }
            assertTrue(blocked.entered.await(1, TimeUnit.SECONDS), "replacement probe did not start")

            engine.pause()
            blocked.release.countDown()
            replacement.await()

            assertEquals(0, runtime.liveProcessCount.get())
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
        } finally {
            blocked.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun transportCallsReturnPromptlyWhileMpvIpcIsWedged() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        runtime.sendIpcResult.set(true)
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        engine.play(PlaybackHandle.Url("song"), quality = null)
        val wedged = runtime.blockNextIpc { it.startsWith("send:song:") && it.contains("volume") }

        try {
            engine.setVolume(0.3f)
            assertTrue(wedged.entered.await(1, TimeUnit.SECONDS), "volume IPC did not reach mpv")

            assertReturnsPromptly("pause") { engine.pause() }
            assertEquals(EngineStatus.PAUSED, engine.state.value.status)
            assertReturnsPromptly("setVolume") { engine.setVolume(0.7f) }
            assertReturnsPromptly("resume") { engine.resume() }
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            assertReturnsPromptly("seekTo") { engine.seekTo(10_000) }
            assertEquals(10_000, engine.state.value.positionMs)
            assertReturnsPromptly("pause again") { engine.pause() }
            assertReturnsPromptly("stop") { engine.stop() }

            wedged.release.countDown()
            withTimeout(2_000) {
                while (runtime.sentIpc.isEmpty()) kotlinx.coroutines.yield()
            }
            // Commands queued for the stopped process are dropped; the wedged one completes.
            kotlinx.coroutines.delay(100)
            assertEquals(listOf("""song:["set_property","volume",30]"""), runtime.sentIpc.toList())
            assertEquals(EngineStatus.IDLE, engine.state.value.status)
        } finally {
            wedged.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun transportIpcIsDeliveredInFifoOrderAfterAWedge() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        runtime.sendIpcResult.set(true)
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        engine.play(PlaybackHandle.Url("song"), quality = null)
        val wedged = runtime.blockNextIpc { it.startsWith("send:song:") && it.contains("volume") }

        try {
            engine.setVolume(0.3f)
            assertTrue(wedged.entered.await(1, TimeUnit.SECONDS), "volume IPC did not reach mpv")
            assertReturnsPromptly("pause") { engine.pause() }
            assertReturnsPromptly("setVolume") { engine.setVolume(0.7f) }
            assertReturnsPromptly("resume") { engine.resume() }
            assertReturnsPromptly("seekTo") { engine.seekTo(10_000) }
            wedged.release.countDown()

            withTimeout(2_000) {
                while (runtime.sentIpc.size < 5) kotlinx.coroutines.yield()
            }
            assertEquals(
                listOf(
                    """song:["set_property","volume",30]""",
                    """song:["set_property","pause",true]""",
                    """song:["set_property","volume",70]""",
                    """song:["set_property","pause",false]""",
                    """song:["set_property","time-pos",10.0]""",
                ),
                runtime.sentIpc.toList(),
            )
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)
            assertEquals(listOf("song"), runtime.liveUrls())
        } finally {
            wedged.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun staleTickerReadAfterStopAndNewPlayDoesNotPublishOldProcessState() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        runtime.properties = { url, name ->
            when {
                name == "eof-reached" -> "no"
                url == "old" && name == "time-pos" -> "999"
                else -> null
            }
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        val wedged = runtime.blockNextIpc { it == "get:old:time-pos" }

        try {
            engine.play(PlaybackHandle.Url("old"), quality = null)
            assertTrue(wedged.entered.await(1, TimeUnit.SECONDS), "ticker read did not start")

            assertReturnsPromptly("stop") { engine.stop() }
            assertEquals(EngineStatus.IDLE, engine.state.value.status)
            engine.play(PlaybackHandle.Url("new"), quality = null)
            assertEquals(EngineStatus.PLAYING, engine.state.value.status)

            wedged.release.countDown()
            kotlinx.coroutines.delay(600)

            val state = engine.state.value
            assertEquals(EngineStatus.PLAYING, state.status)
            assertTrue(state.positionMs < 60_000, "stale old-process position leaked: ${state.positionMs}")
            assertEquals(listOf("new"), runtime.liveUrls())
        } finally {
            wedged.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    @Test
    fun staleTickerReadDoesNotOverrideASeekMadeWhileItWasInFlight() = runBlocking {
        val runtime = FakeDesktopPlaybackRuntime()
        runtime.sendIpcResult.set(true)
        val staleReads = AtomicInteger()
        runtime.properties = { _, name ->
            when (name) {
                "eof-reached" -> "no"
                // Only the in-flight (pre-seek) read reports the old position.
                "time-pos" -> if (staleReads.getAndIncrement() == 0) "999" else null
                else -> null
            }
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        val wedged = runtime.blockNextIpc { it == "get:song:time-pos" }

        try {
            engine.play(PlaybackHandle.Url("song"), quality = null)
            assertTrue(wedged.entered.await(1, TimeUnit.SECONDS), "ticker read did not start")

            assertReturnsPromptly("seekTo") { engine.seekTo(30_000) }
            wedged.release.countDown()
            withTimeout(2_000) {
                while (runtime.sentIpc.none { it.contains("time-pos") }) kotlinx.coroutines.yield()
            }
            kotlinx.coroutines.delay(600)

            val state = engine.state.value
            assertEquals(EngineStatus.PLAYING, state.status)
            assertTrue(
                state.positionMs in 30_000 until 60_000,
                "stale pre-seek position leaked: ${state.positionMs}",
            )
        } finally {
            wedged.release.countDown()
            engine.stop()
            runtime.destroyAll()
        }
    }

    private fun assertReturnsPromptly(name: String, call: () -> Unit) {
        val started = System.nanoTime()
        call()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 200, "$name blocked for ${elapsedMs}ms while mpv IPC was wedged")
    }
}

private class FakeSpotifyReceiver : SpotifyReceiverEvents {
    override val events = MutableSharedFlow<SpotifyReceiverEvent>(extraBufferCapacity = 16)
    override var isAvailable = true
}

private class FakeDesktopPlaybackRuntime : DesktopPlaybackRuntime {
    override var supportsEvents = false
    @Volatile var events = java.util.concurrent.LinkedBlockingQueue<String>()
    override fun openEvents(socket: Path): MpvEventStream {
        val queue = java.util.concurrent.LinkedBlockingQueue<String>()
        events = queue
        return object : MpvEventStream {
            override fun readLine(): String? = queue.take().takeUnless { it == "closed" }
            override fun close() { queue.put("closed") }
        }
    }

    val commands = CopyOnWriteArrayList<List<String>>()
    val liveProcessCount = AtomicInteger()
    val maximumLiveProcesses = AtomicInteger()
    private val probes = ConcurrentHashMap<String, BlockedProbe>()
    private val processes = mutableListOf<FakeProcess>()
    private val urlBySocket = ConcurrentHashMap<Path, String>()

    /** Result returned by [sendIpc]; false by default (as if mpv never answered). */
    val sendIpcResult = AtomicBoolean(false)
    /** "url:command" for every sendIpc, in call order. */
    val sentIpc = CopyOnWriteArrayList<String>()
    /** Answers readProperty(name) for the process playing url; null by default. */
    @Volatile
    var properties: (url: String, name: String) -> String? = { _, _ -> null }
    @Volatile
    private var ipcGate: Pair<(String) -> Boolean, BlockedProbe>? = null

    fun blockProbe(url: String): BlockedProbe = BlockedProbe().also { probes[url] = it }

    /** Blocks the next sendIpc ("send:url:cmd") / readProperty ("get:url:name") matching [matches]. */
    fun blockNextIpc(matches: (String) -> Boolean): BlockedProbe =
        BlockedProbe().also { ipcGate = matches to it }

    private fun gate(call: String) {
        val (matches, probe) = ipcGate ?: return
        if (!matches(call)) return
        ipcGate = null
        probe.entered.countDown()
        assertTrue(probe.release.await(5, TimeUnit.SECONDS), "timed out releasing $call")
    }

    private val entryIds = AtomicInteger()
    override fun loadEntry(command: String, socket: Path): Long? =
        if (sendIpc(command, socket)) entryIds.incrementAndGet().toLong() else null

    var compatibility: (String, String) -> Boolean = { _, _ -> true }
    override fun canPrepare(current: String, next: String): Boolean = compatibility(current, next)
    override fun findOnPath(name: String): String? = "/test/mpv"

    val durationProbes = CopyOnWriteArrayList<String>()
    val replayGainProbes = CopyOnWriteArrayList<String>()
    override fun probeReplayGain(url: String): com.universalmusic.player.domain.playback.ReplayGain? {
        replayGainProbes += url
        return null
    }

    override fun probeDurationMs(url: String): Long? {
        durationProbes += url
        probes[url]?.let { probe ->
            probe.entered.countDown()
            assertTrue(probe.release.await(2, TimeUnit.SECONDS), "timed out releasing $url probe")
        }
        return 60_000
    }

    override fun createIpcPath(): Path = Path.of("/test/ipc-${System.nanoTime()}")

    override fun startProcess(command: List<String>): Process {
        commands += command
        command.firstOrNull { it.startsWith("--input-ipc-server=") }
            ?.let { urlBySocket[Path.of(it.removePrefix("--input-ipc-server="))] = command.last() }
        val process = FakeProcess(command.last()) {
            liveProcessCount.decrementAndGet()
        }
        synchronized(processes) { processes += process }
        val live = liveProcessCount.incrementAndGet()
        maximumLiveProcesses.accumulateAndGet(live, ::maxOf)
        return process
    }

    override fun waitForIpc(socket: Path) = Unit

    override fun sendIpc(commandArrayJson: String, socket: Path): Boolean {
        val call = "${urlBySocket[socket]}:$commandArrayJson"
        gate("send:$call")
        sentIpc += call
        return sendIpcResult.get()
    }

    override fun readProperty(name: String, socket: Path): String? {
        val url = urlBySocket[socket] ?: return null
        gate("get:$url:$name")
        return properties(url, name)
    }

    /** Holds a process watcher here, before it can clear the active process. */
    @Volatile var holdProcessWatcher: CountDownLatch? = null

    override fun deleteIpcPath(path: Path) {
        holdProcessWatcher?.await(5, TimeUnit.SECONDS)
    }

    fun liveUrls(): List<String> = synchronized(processes) {
        processes.filter { it.isAlive }.map { it.url }
    }

    fun destroyAll() {
        synchronized(processes) { processes.toList() }.forEach { it.destroyForcibly() }
    }
}

private class BlockedProbe(
    val entered: CountDownLatch = CountDownLatch(1),
    val release: CountDownLatch = CountDownLatch(1),
)

private class FakeProcess(
    val url: String,
    private val onDestroyed: () -> Unit,
) : Process() {
    private val alive = AtomicBoolean(true)
    private val exited = CountDownLatch(1)

    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf())
    override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())

    override fun waitFor(): Int {
        exited.await()
        return 0
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exited.await(timeout, unit)

    override fun exitValue(): Int {
        check(!alive.get()) { "process is still alive" }
        return 0
    }

    override fun destroy() {
        finish()
    }

    override fun destroyForcibly(): Process {
        finish()
        return this
    }

    override fun isAlive(): Boolean = alive.get()

    private fun finish() {
        if (alive.compareAndSet(true, false)) {
            onDestroyed()
            exited.countDown()
        }
    }
}
