package com.universalmusic.player.data.local

import com.universalmusic.player.data.loudness.LoudnessSubject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real ffmpeg and ffprobe over generated files. */
class FfmpegFeatureAnalyzerTest {
    private val dir = Files.createTempDirectory("kainos-features-").toFile()

    @AfterTest fun cleanUp() { dir.deleteRecursively() }

    private fun analyzer(): LocalFeatureAnalyzer {
        val analyzer = createLocalFeatureAnalyzer()
        assumeTrue("ffmpeg is required", analyzer != null)
        return analyzer!!
    }

    private fun render(name: String, source: String, vararg options: String) = File(dir, name).also { file ->
        assertEquals(0, ProcessBuilder(listOf("ffmpeg", "-v", "error", "-f", "lavfi", "-i", source) + options + file.absolutePath).inheritIO().start().waitFor())
    }

    private fun clicks(bpm: Int, seconds: Int) =
        "aevalsrc='0.8*sin(2*PI*1000*t)*exp(-60*mod(t,60/$bpm))*lt(mod(t,60/$bpm),0.05)':s=48000:d=$seconds"

    private fun script(name: String, body: String) = File(dir, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }.absolutePath

    @Test fun aFileGivesItsTempoWaveformAndIsrcWhateverTheContainerCallsTheTag() = runBlocking<Unit> {
        val analyzer = analyzer()
        val files = listOf(
            render("a b.flac", clicks(128, 30), "-ac", "2", "-metadata", "ISRC=us-rc1-76-07839"),
            render("c.mp3", clicks(128, 30), "-ac", "2", "-metadata", "TSRC=USRC17607839"),
        )
        for (file in files) {
            val analysis = assertNotNull(analyzer.analyse(LoudnessSubject(file.toURI().toASCIIString(), null, null)))
            assertEquals("USRC17607839", analysis.isrc, file.name)
            val features = assertNotNull(analysis.features)
            assertEquals(128.0, assertNotNull(features.bpm), 0.5, file.name)
            assertEquals(255, features.waveform.bars.max())
        }
    }

    @Test fun aBrokenFileIsUnreadableAndAMissingOneIsNotJudged() = runBlocking<Unit> {
        val broken = File(dir, "broken.flac").apply { writeBytes(ByteArray(5_000) { it.toByte() }) }
        assertEquals(LocalFeatureAnalysis(null, null), analyzer().analyse(LoudnessSubject(broken.absolutePath, null, null)))
        assertNull(analyzer().analyse(LoudnessSubject(File(dir, "gone.flac").absolutePath, null, null)))
    }

    @Test fun aKilledDecoderDoesNotCondemnTheFile() = runBlocking<Unit> {
        val file = File(dir, "a.flac").apply { writeText("x") }
        for (signal in listOf("KILL", "TERM")) {
            val analyzer = FfmpegFeatureAnalyzer(script("ffmpeg-$signal", "kill -$signal $$"), null, null)
            assertNull(analyzer.analyse(LoudnessSubject(file.absolutePath, null, null)), signal)
        }
    }

    @Test fun aFileOverThreeHoursIsNotDecoded() = runBlocking<Unit> {
        analyzer()
        val ffprobe = script("ffprobe", """echo '{"streams":[],"format":{"duration":"10801.0","tags":{"ISRC":"USRC17607839"}}}'""")
        val decoded = File(dir, "decoded")
        val file = File(dir, "mix.flac").apply { writeText("x") }
        val analyzer = FfmpegFeatureAnalyzer(script("ffmpeg", "touch '${decoded.absolutePath}'"), ffprobe, null)
        assertEquals(LocalFeatureAnalysis(null, "USRC17607839"), analyzer.analyse(LoudnessSubject(file.absolutePath, null, null)))
        assertFalse(decoded.exists())
    }

    @Test fun cancellingLeavesNoProcessBehind() = runBlocking<Unit> {
        val pidFile = File(dir, "pid")
        // Writes a little audio, then hangs with the pipe open.
        val ffmpeg = script("ffmpeg-hang", "echo $$ > '${pidFile.absolutePath}'; head -c 100000 /dev/zero; exec sleep 600")
        val file = File(dir, "a.flac").apply { writeText("x") }
        val done = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            try { FfmpegFeatureAnalyzer(ffmpeg, null, null).analyse(LoudnessSubject(file.absolutePath, null, null)) } finally { done.complete(Unit) }
        }
        withTimeout(10_000) { while (pidFile.takeIf { it.exists() }?.readText().isNullOrBlank()) delay(20) }
        val pid = pidFile.readText().trim().toLong()
        withTimeout(5_000) { job.cancelAndJoin(); done.await() }
        withTimeout(5_000) { while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) delay(20) }
    }

    @Test fun theDecoderRunsAtTheLowestPriorityOnOneThreadOverTheWholeFile() {
        val command = FfmpegFeatureAnalyzer("/usr/bin/ffmpeg", null, "/usr/bin/nice", "/usr/bin/ionice").command("/m/a.flac")
        assertEquals(listOf("/usr/bin/ionice", "-c", "3", "/usr/bin/nice", "-n", "19", "/usr/bin/ffmpeg"), command.take(7))
        assertEquals(listOf("1", "1"), command.zipWithNext().filter { it.first in setOf("-threads", "-filter_threads") }.map { it.second })
        assertFalse("-ss" in command)
    }

    @Test fun probeOutputGivesTheFirstValidIsrcFromFormatOrStream() {
        fun isrc(json: String) = parseFeatureProbe(json).isrc
        assertEquals("USRC17607839", isrc("""{"format":{"tags":{"Isrc":"usrc17607839"}}}"""))
        assertEquals("GBAYE0601498", isrc("""{"streams":[{"tags":{"TSRC":"GBAYE0601498"}}],"format":{"tags":{"ISRC":"none"}}}"""))
        assertEquals("GBAYE0601498", isrc("""{"format":{"tags":{"ISRC":"GBAYE0601498;USRC17607839"}}}"""))
        assertNull(isrc("""{"format":{"tags":{"ISRC":"000000000000"}}}"""))
        assertEquals(FeatureProbe(1_500, null), parseFeatureProbe("""{"streams":[{}],"format":{"duration":"1.5"}}"""))
        assertEquals(FeatureProbe(), parseFeatureProbe("not json"))
        assertTrue(parseFeatureProbe("""{"format":{"duration":"N/A"}}""").durationMs == null)
    }
}
