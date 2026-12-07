package com.universalmusic.player.data.local

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.loudness.loudnessLocationKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

actual fun createLocalEqAnalyzer(): LocalEqAnalyzer? =
    onPath("ffmpeg")?.let { ffmpeg -> FfmpegSpectrumAnalyzer(ffmpeg, onPath("nice"), onPath("ionice")) }

/**
 * Decodes a file to mono 44.1 kHz float PCM with ffmpeg at the lowest CPU and I/O priority, one
 * thread, and sums its spectrum per octave band. A file up to [WHOLE_FILE_MS] long is read whole;
 * a longer one (a two-hour mix) as [SEGMENTS] excerpts of [SEGMENT_SECONDS] spread across it, so
 * no file costs more than a few seconds of decoding.
 */
internal class FfmpegSpectrumAnalyzer(private val ffmpeg: String, private val nice: String?, private val ionice: String? = null) : LocalEqAnalyzer {
    override suspend fun bandLevels(subject: LoudnessSubject): List<Double>? {
        val path = loudnessLocationKey(subject.location)
        if (!File(path).isFile) return null
        val process = ProcessBuilder(command(path, subject.durationMs))
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val shutdown = Thread({ process.destroyForcibly() }, "kainos-eq-stop")
        Runtime.getRuntime().addShutdownHook(shutdown)
        process.outputStream.close()
        return try {
            coroutineScope {
                // A blocked pipe read ignores interrupts; killing ffmpeg is what ends it on cancel.
                val killer = launch { try { awaitCancellation() } finally { process.destroyForcibly() } }
                val spectrum = async(Dispatchers.IO) { readSpectrum(process) }
                spectrum.await().also { killer.cancel() }
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            try { Runtime.getRuntime().removeShutdownHook(shutdown) } catch (_: IllegalStateException) {
                // JVM shutdown is already running this hook.
            }
        }
    }

    private suspend fun readSpectrum(process: Process): List<Double>? {
        val spectrum = OctaveSpectrum(SAMPLE_RATE)
        val bytes = ByteArray(64 * 1024)
        val floats = FloatArray(bytes.size / 4)
        var carry = 0
        process.inputStream.use { input ->
            while (true) {
                val read = input.read(bytes, carry, bytes.size - carry)
                if (read < 0) break
                val available = carry + read
                val whole = available / 4
                ByteBuffer.wrap(bytes, 0, whole * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats, 0, whole)
                spectrum.add(floats, whole)
                carry = available - whole * 4
                bytes.copyInto(bytes, 0, whole * 4, available)
                currentCoroutineContext().ensureActive()
            }
        }
        val exit = withContext(Dispatchers.IO) { process.waitFor() }
        return if (exit == 0) spectrum.bandLevelsDb() else null
    }

    internal fun command(path: String, durationMs: Long?): List<String> = buildList {
        if (ionice != null) addAll(listOf(ionice, "-c", "3"))
        if (nice != null) addAll(listOf(nice, "-n", "19"))
        addAll(listOf(ffmpeg, "-nostdin", "-hide_banner", "-v", "error", "-threads", "1"))
        val starts = segmentStarts(durationMs)
        if (starts == null) {
            addAll(listOf("-t", (WHOLE_FILE_MS / 1_000).toString(), "-i", path, "-map", "0:a:0"))
            addAll(listOf("-filter_threads", "1", "-af", "aresample=$SAMPLE_RATE,aformat=sample_fmts=flt:channel_layouts=mono"))
        } else {
            for (start in starts) addAll(listOf("-ss", String.format(Locale.ROOT, "%.3f", start), "-t", SEGMENT_SECONDS.toString(), "-i", path))
            val inputs = starts.indices.joinToString("") { "[$it:a:0]" }
            addAll(listOf("-filter_threads", "1", "-filter_complex",
                "${inputs}concat=n=${starts.size}:v=0:a=1,aresample=$SAMPLE_RATE,aformat=sample_fmts=flt:channel_layouts=mono[eq]",
                "-map", "[eq]"))
        }
        addAll(listOf("-f", "f32le", "-"))
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        const val WHOLE_FILE_MS = 8 * 60_000L
        const val SEGMENTS = 12
        const val SEGMENT_SECONDS = 15

        /** Excerpt start times in seconds, centred in equal slices of the file; null reads it whole. */
        internal fun segmentStarts(durationMs: Long?): List<Double>? {
            if (durationMs == null || durationMs <= WHOLE_FILE_MS) return null
            val slice = durationMs / 1_000.0 / SEGMENTS
            return List(SEGMENTS) { index -> (index + 0.5) * slice - SEGMENT_SECONDS / 2.0 }
        }
    }
}
