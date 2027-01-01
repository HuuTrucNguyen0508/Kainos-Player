package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.*
import com.universalmusic.player.domain.playback.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.*
import org.junit.Assume.assumeTrue

/** Real mpv rendering raw PCM: levelling per file from tags or analysis, exact at the gapless boundary. */
class DesktopLevellingPcmTest {
    private val root: File = Files.createTempDirectory("kainos-levelling-").toFile()

    @AfterTest fun cleanUp() { root.deleteRecursively() }

    @BeforeTest fun tools() {
        for (tool in listOf("mpv", "ffmpeg", "ffprobe")) {
            assumeTrue("$tool is required", SystemDesktopPlaybackRuntime.findOnPath(tool) != null)
        }
    }

    @Test fun reportsMpvOutputAfterResamplingAndChannelConversion() = runBlocking {
        val runtime = object : DesktopPlaybackRuntime by SystemDesktopPlaybackRuntime {
            lateinit var socket: java.nio.file.Path
            override fun createIpcPath() = SystemDesktopPlaybackRuntime.createIpcPath().also { socket = it }
            override fun startProcess(command: List<String>) = SystemDesktopPlaybackRuntime.startProcess(
                command + listOf("--ao=null", "--audio-samplerate=48000", "--audio-channels=stereo", "--audio-format=s16"),
            )
        }
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime)
        val input = untagged()
        try {
            for (gapless in listOf(false, true)) {
                engine.configureGapless(gapless)
                engine.play(PlaybackHandle.Url(input.absolutePath), null, if (gapless) 2 else 1)
                val state = withTimeout(5_000) { engine.state.first { it.outputFormat != null } }
                assertEquals(AudioOutputFormat("mpv", 48_000, "s16", 2), state.outputFormat)
                assertTrue(runtime.sendIpc("""["set_property","audio-samplerate",32000]""", runtime.socket))
                val changed = withTimeout(5_000) { engine.state.first { it.outputFormat?.sampleRateHz == 32_000 } }
                assertEquals(state.playGeneration, changed.playGeneration)
                engine.stop()
                assertNull(engine.state.value.outputFormat)
            }
        } finally { engine.stop() }
    }

    /** A 441 Hz tone at 1/8 full scale. */
    private fun tone(name: String, vararg tags: Pair<String, String>): File = tone(name, 441, *tags)

    private fun tone(name: String, frequency: Int, vararg tags: Pair<String, String>): File = File(root, name).also { file ->
        val command = mutableListOf("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=$frequency:sample_rate=44100:duration=$SECONDS")
        tags.forEach { (key, value) -> command += listOf("-metadata", "$key=$value") }
        command += listOf("-c:a", "flac", file.absolutePath)
        assertEquals(0, ProcessBuilder(command).inheritIO().start().waitFor())
    }

    private fun quiet() = tone("quiet.flac", "REPLAYGAIN_TRACK_GAIN" to "-13.00 dB", "REPLAYGAIN_TRACK_PEAK" to "0.100000")
    private fun untagged() = tone("untagged.flac")
    /** +3 dB plus the 7 dB preamp asks for +10 dB; the 0.5 peak allows only +6.02 dB. */
    private fun hot() = tone("hot.flac", "REPLAYGAIN_TRACK_GAIN" to "+3.00 dB", "REPLAYGAIN_TRACK_PEAK" to "0.500000")

    /** [asUri] gives the `file:/path` form hearted-cache entries store (`File.toURI()`), not a plain path. */
    private fun track(index: Int, file: File, asUri: Boolean = false) = Track("$index", file.name, emptyList(), durationMs = SECONDS * 1_000L,
        sources = listOf(PlaybackSource(ProviderId.LOCAL, "$index", isPlayable = true,
            handle = PlaybackHandle.Url(if (asUri) file.toURI().toASCIIString() else file.absolutePath, durationMs = SECONDS * 1_000L))))

    private companion object {
        const val SECONDS = 3
        const val FRAMES = 44_100 * SECONDS
        const val UNITY = 0.125
        const val MINUS_6_DB = 0.125 * 0.501187
        const val PLUS_6_DB = 0.25
    }

    private class Run(val pcm: FloatArray, val levelling: List<Levelling>, val spawns: Int)

    /**
     * The session stops mpv as soon as the last file's decoder ends, and a kill then loses what
     * ao_pcm had not written yet. Stopping waits for the whole render, then lets mpv close the file.
     */
    private class FlushingOnStop(private val output: File, private val bytes: Long, private val process: Process) : Process() {
        override fun getOutputStream() = process.outputStream
        override fun getInputStream() = process.inputStream
        override fun getErrorStream() = process.errorStream
        override fun waitFor() = process.waitFor()
        override fun waitFor(timeout: Long, unit: TimeUnit) = process.waitFor(timeout, unit)
        override fun exitValue() = process.exitValue()
        override fun destroy() = process.destroy()
        override fun isAlive() = process.isAlive
        override fun destroyForcibly(): Process {
            val deadline = System.currentTimeMillis() + 5_000
            while (output.length() < bytes && process.isAlive && System.currentTimeMillis() < deadline) Thread.sleep(10)
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            return this
        }
    }

    /**
     * Plays [files] gaplessly, paced to real time like a sound card so every state lasts long
     * enough to observe. [whilePlaying] runs against the live process during playback.
     */
    private fun render(
        files: List<File>,
        levelling: Boolean,
        asUri: Boolean = false,
        loudness: LoudnessLookup = LoudnessLookup.None,
        equalizer: EqualizerLookup = EqualizerLookup.None,
        eq: Boolean = true,
        framesPerFile: Int = FRAMES,
        whilePlaying: suspend (PlayerSession, (String) -> String?) -> Unit = { _, _ -> },
    ): Run = runBlocking {
        val output = File(root, "out-${System.nanoTime()}.raw")
        var socket = java.nio.file.Path.of("/tmp/nonexistent-levelling-proof")
        var spawns = 0
        val runtime = object : DesktopPlaybackRuntime by SystemDesktopPlaybackRuntime {
            override fun createIpcPath(): java.nio.file.Path = SystemDesktopPlaybackRuntime.createIpcPath().also { socket = it }
            override fun startProcess(command: List<String>): Process {
                spawns++
                // A reopened output would truncate the file and fail the sample count.
                return FlushingOnStop(output, 4L * framesPerFile * files.size, ProcessBuilder(command.filter { it != "--really-quiet" } +
                    listOf("--no-config", "--ao=pcm", "--ao-pcm-waveheader=no", "--ao-pcm-file=${output.absolutePath}",
                        "--audio-format=float", "--audio-channels=mono", "--af-pre=@pace:lavfi=[arealtime]"))
                    .redirectOutput(File(root, "mpv-$spawns.log")).redirectErrorStream(true).start())
            }
        }
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val engine = DesktopPlaybackEngine(spotifyStarter = {}, runtime = runtime, loudness = loudness, equalizer = equalizer)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val session = PlayerSession(engine, DefaultSourceResolver(), scope, confineTo = dispatcher,
            initialPreferences = PlaybackPreferences(volumeLevelling = levelling, perTrackEqualizer = eq))
        val seen = mutableListOf<Levelling?>()
        val watcher = scope.launch { session.nowPlaying.collect { if (seen.lastOrNull() != it.levelling) seen += it.levelling } }
        try {
            session.play(files.mapIndexed { index, file -> track(index, file, asUri) })
            val property = { name: String -> runtime.readProperty(name, socket) }
            withTimeout(5_000) {
                // The session keeps one successor behind the playing file.
                while (property("playlist-count") != minOf(files.size, 2).toString()) delay(10)
                session.nowPlaying.first { it.levelling != null }
            }
            whilePlaying(session, property)
            withTimeout(20_000) {
                session.nowPlaying.first { it.track?.canonicalId == "${files.lastIndex}" && !it.isPlaying && !it.buffering }
            }
            assertNull(session.nowPlaying.value.error)
            watcher.cancel()
            engine.stop()
            val bytes = output.readBytes()
            val samples = FloatArray(bytes.size / 4)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(samples)
            Run(samples, seen.filterNotNull(), spawns)
        } finally {
            watcher.cancel()
            engine.stop()
            scope.cancel()
            dispatcher.close()
        }
    }

    private fun peak(pcm: FloatArray, from: Int, to: Int): Double = (from until to).maxOf { abs(pcm[it].toDouble()) }

    /** Every 10 ms window of each file sits at its own level, up to the boundary sample. */
    private fun assertLevels(pcm: FloatArray, vararg peaks: Double) {
        assertEquals(FRAMES * peaks.size, pcm.size, "No sample may be dropped or inserted at a boundary")
        peaks.forEachIndexed { file, expected ->
            for (window in 0 until FRAMES / 441) {
                val start = file * FRAMES + window * 441
                val actual = peak(pcm, start, start + 441)
                assertEquals(expected, actual, 0.0005, "file $file window $window")
            }
        }
    }

    @Test fun tagGainChangesOnTheFirstSampleOfTheNextGaplessFile() {
        val run = render(listOf(quiet(), untagged()), levelling = true)
        assertEquals(1, run.spawns, "The boundary must stay inside one mpv process")
        assertLevels(run.pcm, MINUS_6_DB, UNITY)
        assertEquals(listOf(Levelling.Applied(-6.0), Levelling.Untagged), run.levelling)
    }

    @Test fun peakLimitCapsTheGainAcrossTaggedFiles() {
        val run = render(listOf(hot(), quiet()), levelling = true)
        assertEquals(1, run.spawns)
        assertLevels(run.pcm, PLUS_6_DB, MINUS_6_DB)
        assertEquals(6.0206, (run.levelling.first() as Levelling.Applied).gainDb, 0.0001)
        assertEquals(Levelling.Applied(-6.0), run.levelling.last())
    }

    @Test fun heartedCacheFileUrisPlayInOneProcessLikePaths() {
        val run = render(listOf(untagged(), quiet()), levelling = false, asUri = true)
        assertEquals(1, run.spawns, "The appended cache file must join the same mpv process")
        assertLevels(run.pcm, UNITY, UNITY)
    }

    @Test fun offPlaysEveryFileAtItsOwnLevel() {
        val run = render(listOf(quiet(), hot()), levelling = false)
        assertLevels(run.pcm, UNITY, UNITY)
        assertEquals(listOf(Levelling.Off), run.levelling)
    }

    @Test fun turningItOffReachesTheTrackAlreadyLoaded() {
        val run = render(listOf(quiet()), levelling = true) { session, property ->
            assertTrue(property("af").orEmpty().contains("volume=0.501187"))
            withTimeout(5_000) { while ((property("time-pos")?.toDoubleOrNull() ?: 0.0) < 1.0) delay(10) }
            session.updatePreferences(PlaybackPreferences(volumeLevelling = false))
            withTimeout(5_000) { while (!property("af").orEmpty().contains("volume=1.000000")) delay(10) }
        }
        assertEquals(FRAMES, run.pcm.size, "Changing the filter mid-track must not skip audio")
        assertEquals(MINUS_6_DB, peak(run.pcm, 0, 44_100 / 2), 0.0005, "Levelled before the switch")
        assertEquals(UNITY, peak(run.pcm, FRAMES - 44_100, FRAMES), 0.0005, "Own level after the switch")
        assertEquals(listOf(Levelling.Applied(-6.0), Levelling.Off), run.levelling)
    }

    /** Measurements keyed by file name, as the loudness repository keys them by path. */
    private fun measured(vararg entries: Pair<File, TrackLoudness>) = LoudnessLookup { location ->
        entries.firstOrNull { (file, _) -> location.endsWith(file.name) }?.second
    }

    @Test fun analysedLoudnessLevelsUntaggedFilesAndTagsStillWin() {
        val untagged = untagged()
        val quiet = quiet()
        // -12 LUFS wants -18 - (-12) + 7 = +1 dB; the -6 dBTP peak allows it. Rounded to +1 dB below.
        val measuredLoud = TrackLoudness(MeasuredLoudness(-12.0, -6.0))
        val run = render(listOf(untagged, quiet), levelling = true,
            loudness = measured(untagged to measuredLoud, quiet to TrackLoudness(MeasuredLoudness(-30.0, -20.0))))
        assertEquals(1, run.spawns)
        assertLevels(run.pcm, UNITY * 1.122018, MINUS_6_DB)
        assertEquals(listOf(Levelling.Applied(1.0, GainSource.ANALYSED), Levelling.Applied(-6.0)), run.levelling)
    }

    @Test fun analysedBoostStopsOneDecibelBelowTheTruePeak() {
        val untagged = untagged()
        // -30 LUFS wants +19 dB; a -7 dBTP true peak allows only +6 dB.
        val run = render(listOf(untagged), levelling = true,
            loudness = measured(untagged to TrackLoudness(MeasuredLoudness(-30.0, -7.0))))
        assertEquals(UNITY * 1.995262, peak(run.pcm, 0, FRAMES), 0.0005)
        assertEquals(listOf(Levelling.Applied(6.0, GainSource.ANALYSED)), run.levelling)
    }

    @Test fun aGaplessJoinInsideAnAlbumUsesTheAlbumGain() {
        val first = untagged()
        val second = tone("second.flac")
        val third = tone("third.flac")
        val album = MeasuredLoudness(-15.0, -6.0) // +4 dB
        val run = render(listOf(first, second, third), levelling = true, loudness = measured(
            first to TrackLoudness(MeasuredLoudness(-9.0, -6.0), album, "album"), // album gain from the first track
            second to TrackLoudness(MeasuredLoudness(-21.0, -6.0), album, "album"), // album, not +5 dB (capped)
            third to TrackLoudness(MeasuredLoudness(-11.0, -6.0), null, "other"), // another album: its own 0 dB
        ))
        assertEquals(1, run.spawns)
        assertLevels(run.pcm, UNITY * 1.584893, UNITY * 1.584893, UNITY)
        assertEquals(listOf(4.0, 0.0), run.levelling.map { (it as Levelling.Applied).gainDb })
    }

    private fun curve(vararg bands: Pair<Int, Double>) =
        EqCurve.rounded(List(EqBands.COUNT) { band -> bands.firstOrNull { it.first == band }?.second ?: 0.0 })

    /** What our biquad design says the curve does to a 1 kHz tone, preamp included: the phone's math checked against ffmpeg. */
    private fun at1k(curve: EqCurve) = UNITY * 10.0.pow((PeakingEq.preampDb(curve, 44_100.0) + PeakingEq.cascade(curve, 44_100.0).sumOf { it.magnitudeDb(1_000.0, 44_100.0) }) / 20)

    /** Each 10 ms window after a 50 ms filter settle, from [fromFrame] to [toFrame]. */
    private fun assertSteady(pcm: FloatArray, expected: Double, fromFrame: Int, toFrame: Int, label: String) {
        for (start in (fromFrame + 2_205) until toFrame - 441 step 441) {
            assertEquals(expected, peak(pcm, start, start + 441), 0.0006, "$label at frame $start")
        }
    }

    private class MutableCurves(var curves: Map<String, EqCurve>) : EqualizerLookup {
        override fun equalizerOf(location: String) = curves.entries.firstOrNull { location.endsWith(it.key) }?.value
    }

    @Test fun overlappingBoostsLeaveHeadroomInRealMpvPcm() {
        val file = File(root, "full-scale.flac")
        assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i",
            "aevalsrc=0.9*sin(2*PI*8055*t):s=44100:d=$SECONDS", "-c:a", "flac", file.absolutePath)
            .inheritIO().start().waitFor())
        val run = render(listOf(file), levelling = false,
            equalizer = EqualizerLookup { EqCurve(List(EqBands.COUNT) { 4.0 }) })
        assertEquals(0.9, peak(run.pcm, FRAMES / 2, FRAMES), 0.015, "Steady peak after EQ")
    }

    @Test fun aBandAtOrNearNyquistDoesNotAttenuateTheFileInMpv() {
        for (rate in listOf(32_000, 35_200)) {
            val file = File(root, "low-rate-$rate.flac")
            assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i",
                "sine=frequency=1000:sample_rate=$rate:duration=$SECONDS", "-c:a", "flac", file.absolutePath)
                .inheritIO().start().waitFor())
            val run = render(listOf(file), levelling = false, framesPerFile = rate * SECONDS,
                equalizer = EqualizerLookup { EqCurve.Flat.withBand(9, 12.0) })
            assertEquals(UNITY, peak(run.pcm, run.pcm.size / 2, run.pcm.size), 0.0006, "PCM peak at $rate Hz")
        }
    }

    @Test fun eachFileGetsItsOwnCurveFromItsFirstGaplessSample() {
        val boosted = tone("boosted.flac", 1_000)
        val other = tone("other.flac", 1_000)
        // +4 dB at 1 kHz, minus the 4 dB preamp: the boosted band comes back to unity. +4 dB at 125 Hz
        // instead leaves 1 kHz under the preamp, 4 dB quieter (less a sliver of the 125 Hz skirt).
        val atBand = curve(5 to 4.0)
        val elsewhere = curve(2 to 4.0)
        val run = render(listOf(boosted, other), levelling = false,
            equalizer = MutableCurves(mapOf("boosted.flac" to atBand, "other.flac" to elsewhere)))
        assertEquals(1, run.spawns, "The boundary must stay inside one mpv process")
        assertEquals(FRAMES * 2, run.pcm.size, "No sample may be dropped or inserted at a boundary")
        assertEquals(UNITY, at1k(atBand), 1e-9)
        assertEquals(UNITY * 0.630957, at1k(elsewhere), 0.001)
        assertSteady(run.pcm, at1k(atBand), 0, FRAMES, "boosted band")
        assertSteady(run.pcm, at1k(elsewhere), FRAMES, 2 * FRAMES, "other band boosted")
    }

    @Test fun aCurveReceivedAfterPreparingTheSuccessorReachesItsGaplessOutput() {
        val first = tone("first.flac", 1_000)
        val second = tone("second.flac", 1_000)
        val curves = MutableCurves(mapOf("first.flac" to curve(5 to -3.0)))
        val run = render(listOf(first, second), levelling = false, equalizer = curves) { session, _ ->
            // render has observed the successor in mpv's playlist with no curve.
            curves.curves = curves.curves + ("second.flac" to curve(5 to -6.0))
            session.refreshEqualizer()
        }
        assertEquals(1, run.spawns)
        assertEquals(2 * FRAMES, run.pcm.size)
        assertSteady(run.pcm, UNITY * 0.707946, 0, FRAMES, "outgoing keeps its curve")
        assertSteady(run.pcm, UNITY * 0.501187, FRAMES, 2 * FRAMES, "successor gets the new curve")
    }

    @Test fun anEditAndATurnOffReachTheTrackPlayingWithoutReopeningTheOutput() {
        val file = tone("edited.flac", 1_000)
        val curves = MutableCurves(mapOf("edited.flac" to curve(5 to -6.0)))
        var editedAt = 0
        var offAt = 0
        val run = render(listOf(file), levelling = false, equalizer = curves) { session, property ->
            assertTrue(property("af").orEmpty().contains("equalizer=f=1000:t=o:w=1:g=-6.0:r=f64"), property("af"))
            assertEquals(10, Regex("equalizer=").findAll(property("af").orEmpty()).count(), "ten bands, always")
            withTimeout(5_000) { while ((property("time-pos")?.toDoubleOrNull() ?: 0.0) < 0.8) delay(10) }
            curves.curves = mapOf("edited.flac" to curve(5 to -3.0))
            session.refreshEqualizer()
            withTimeout(5_000) { while (!property("af").orEmpty().contains("g=-3.0")) delay(10) }
            editedAt = ((property("time-pos")?.toDoubleOrNull() ?: 0.0) * 44_100).toInt()
            withTimeout(5_000) { while ((property("time-pos")?.toDoubleOrNull() ?: 0.0) < 1.8) delay(10) }
            session.updatePreferences(PlaybackPreferences(volumeLevelling = false, perTrackEqualizer = false))
            withTimeout(5_000) { while (property("af").orEmpty().contains("g=-3.0")) delay(10) }
            offAt = ((property("time-pos")?.toDoubleOrNull() ?: 0.0) * 44_100).toInt()
            assertEquals(10, Regex("equalizer=").findAll(property("af").orEmpty()).count(), "off keeps the same graph at 0 dB")
        }
        assertEquals(1, run.spawns)
        assertEquals(FRAMES, run.pcm.size, "Replacing the filter mid-track must not reopen the output or skip audio")
        assertSteady(run.pcm, UNITY * 0.501187, 0, 30_000, "-6 dB before the edit")
        assertSteady(run.pcm, UNITY * 0.707946, editedAt + 22_050, 75_000, "-3 dB after the edit")
        assertSteady(run.pcm, UNITY, offAt + 22_050, FRAMES, "own level once off")
    }

    @Test fun ffprobeReportsOnlyGainFfmpegApplies() {
        assertEquals(ReplayGain(-13.0, 0.1), SystemDesktopPlaybackRuntime.probeReplayGain(quiet().absolutePath))
        assertNull(SystemDesktopPlaybackRuntime.probeReplayGain(untagged().absolutePath))
        val opus = File(root, "tagged.opus")
        assertEquals(0, ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=duration=1",
            "-metadata", "REPLAYGAIN_TRACK_GAIN=-13.00 dB", "-c:a", "libopus", opus.absolutePath).inheritIO().start().waitFor())
        assertNull(SystemDesktopPlaybackRuntime.probeReplayGain(opus.absolutePath), "ffmpeg exports no ReplayGain for Opus")
        assertNull(SystemDesktopPlaybackRuntime.probeReplayGain("https://example.invalid/stream.flac"))
    }
}
