package com.universalmusic.player.data.local

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.domain.playback.AutoEq
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real ffmpeg over generated audio: the band levels and curve the desktop pass stores. */
class FfmpegSpectrumAnalyzerTest {
    private fun render(dir: File, name: String, source: String, filter: String? = null): File = File(dir, name).also { file ->
        val command = mutableListOf("ffmpeg", "-v", "error", "-f", "lavfi", "-i", source)
        if (filter != null) command += listOf("-af", filter)
        command += listOf("-ac", "2", file.absolutePath)
        assertEquals(0, ProcessBuilder(command).inheritIO().start().waitFor())
    }

    @Test fun aLowPassedNoiseFileGetsABrighterCurveThanAHighPassedOne() = runBlocking<Unit> {
        val analyzer = createLocalEqAnalyzer()
        assumeTrue("ffmpeg is required", analyzer != null)
        val dir = Files.createTempDirectory("kainos-eq-").toFile()
        try {
            // Brown noise falls 3 dB per octave band, a little darker than the target; low-passed it is
            // clearly dark. White noise rises 3 dB per octave band: far brighter than music.
            val dark = render(dir, "dark one.flac", "anoisesrc=color=brown:amplitude=0.3:sample_rate=48000:duration=6:seed=3", "lowpass=f=2000:p=1")
            val bright = render(dir, "bright.mp3", "anoisesrc=color=white:amplitude=0.3:sample_rate=48000:duration=6:seed=3")
            val darkCurve = AutoEq.curve(assertNotNull(analyzer!!.bandLevels(LoudnessSubject(dark.toURI().toASCIIString(), null, null))))
            val brightCurve = AutoEq.curve(assertNotNull(analyzer.bandLevels(LoudnessSubject(bright.absolutePath, null, null))))
            assertTrue(darkCurve.gainsDb[8] > 0 && darkCurve.gainsDb[1] <= 0, "dark: $darkCurve")
            assertTrue(brightCurve.gainsDb[8] < 0 && brightCurve.gainsDb[1] >= 0, "bright: $brightCurve")
            assertNull(analyzer.bandLevels(LoudnessSubject(File(dir, "missing.flac").absolutePath, null, null)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun aLongMixIsReadAsTwelveExcerptsAndStillAnalysed() = runBlocking<Unit> {
        val analyzer = createLocalEqAnalyzer()
        assumeTrue("ffmpeg is required", analyzer != null)
        val dir = Files.createTempDirectory("kainos-eq-long-").toFile()
        try {
            val long = render(dir, "mix.flac", "sine=frequency=1000:sample_rate=44100:duration=600")
            // The excerpt bound itself is checked by commandsRunAtTheLowestPriorityAndBoundLongFiles;
            // a wall-clock limit here failed on a loaded CI runner (ffmpeg runs at nice 19).
            val levels = assertNotNull(analyzer!!.bandLevels(LoudnessSubject(long.absolutePath, null, null, durationMs = 600_000)))
            assertEquals(5, levels.indexOf(levels.max()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun commandsRunAtTheLowestPriorityAndBoundLongFiles() {
        val analyzer = FfmpegSpectrumAnalyzer("/usr/bin/ffmpeg", "/usr/bin/nice", "/usr/bin/ionice")
        val short = analyzer.command("/m/a.flac", 240_000)
        assertEquals(listOf("/usr/bin/ionice", "-c", "3", "/usr/bin/nice", "-n", "19", "/usr/bin/ffmpeg"), short.take(7))
        assertEquals(1, short.count { it == "-i" })
        val mix = analyzer.command("/m/mix.flac", 2 * 60 * 60_000L)
        assertEquals(12, mix.count { it == "-i" })
        val starts = FfmpegSpectrumAnalyzer.segmentStarts(2 * 60 * 60_000L)!!
        assertEquals(292.5, starts.first(), 0.001)
        assertTrue(starts.last() + FfmpegSpectrumAnalyzer.SEGMENT_SECONDS <= 7_200)
    }
}
