package com.universalmusic.player.platform

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.universalmusic.player.domain.playback.EqBands
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.PeakingEq
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LevellingAudioProcessorTest {
    private val curves = mutableMapOf<String, EqCurve?>()
    private val processor = LevellingAudioProcessor().apply { equalizer = EqualizerLookup(curves::get) }
    private val pcm16 = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    private fun format(vararg tags: VorbisComment) =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setMetadata(Metadata(*tags)).build()

    /** -13 dB with peak 0.1 levels to -6 dB, which is a factor of 0.501187. */
    private val tagged = format(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-13.00 dB"), VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.100000"))
    private val untagged = format(VorbisComment("TITLE", "Next"))

    private fun process(vararg samples: Short): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach(input::putShort)
        input.flip()
        processor.queueInput(input)
        val output = processor.output.asShortBuffer()
        return ShortArray(output.remaining()).also(output::get)
    }

    /** What DefaultAudioSink does: configure the format, then flush once the previous stream drained. */
    private fun startStream(format: Format) {
        processor.stage(format)
        processor.configure(pcm16)
        processor.flush()
    }

    @Test fun appliesTheTrackGainToEverySample() {
        startStream(tagged)
        assertArrayEquals(shortArrayOf(5012, -5012, 16422, -16423), process(10_000, -10_000, 32_767, -32_768))
    }

    @Test fun theOutgoingItemKeepsItsGainUntilTheSinkSwitchesStreams() {
        startStream(tagged)
        // The sink is told about the next item before the outgoing one has drained.
        processor.stage(untagged)
        processor.configure(pcm16)
        assertArrayEquals("Outgoing tail, still levelled", shortArrayOf(5012), process(10_000))
        processor.flush()
        assertArrayEquals("First sample of the next item, at its own level", shortArrayOf(10_000), process(10_000))
    }

    @Test fun offPlaysAtTheFileLevel() {
        startStream(tagged)
        processor.enabled = false
        assertArrayEquals(shortArrayOf(10_000), process(10_000))
    }

    @Test fun aSeekKeepsTheGainOfTheItemPlaying() {
        startStream(tagged)
        processor.flush()
        assertArrayEquals(shortArrayOf(5012), process(10_000))
    }
    @Test fun delayedOutputFormatsCarryTheirOwnGainAcrossLookaheadSkipAndSeek() {
        val first = untagged.buildUpon().setCustomData(ItemLevel(com.universalmusic.player.domain.playback.ReplayGain(-13.0, 0.1), null)).build()
        val next = untagged.buildUpon().setCustomData(ItemLevel(com.universalmusic.player.domain.playback.ReplayGain(-7.0, 0.1), null)).build()
        // The decoder can read the next item before the previous format reaches the sink.
        startStream(first)
        assertArrayEquals(shortArrayOf(5012), process(10_000))
        processor.stage(next)
        processor.configure(pcm16)
        assertArrayEquals(shortArrayOf(5012), process(10_000))
        processor.flush()
        assertArrayEquals(shortArrayOf(10_000), process(10_000))
        // A skip discards the pending stream; a seek keeps this output format's gain.
        startStream(first)
        processor.flush()
        assertArrayEquals(shortArrayOf(5012), process(10_000))
        startStream(untagged)
        assertArrayEquals(shortArrayOf(10_000), process(10_000))
    }

    private val pcmFloat = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)

    private fun curve(vararg bands: Pair<Int, Double>) =
        EqCurve.rounded(List(EqBands.COUNT) { band -> bands.firstOrNull { it.first == band }?.second ?: 0.0 })

    private fun eqItem(key: String, curve: EqCurve?): Format {
        curves[key] = curve
        return untagged.buildUpon().setCustomData(ItemLevel(null, key)).build()
    }

    private fun startFloat(format: Format) {
        processor.stage(format)
        processor.configure(pcmFloat)
        processor.flush()
    }

    /** Peak of the right channel over the last half of [seconds] of a stereo 1 kHz sine at 0.25, fed as one buffer per 10 ms. */
    private fun peakOf1kHz(seconds: Double = 0.5, phase: IntArray = intArrayOf(0)): Double {
        var peak = 0.0
        val frames = (seconds * 44_100).toInt()
        for (chunk in 0 until frames / 441) {
            val input = ByteBuffer.allocateDirect(441 * 8).order(ByteOrder.nativeOrder())
            repeat(441) {
                val value = (0.25 * sin(2 * PI * 1_000 * phase[0]++ / 44_100)).toFloat()
                input.putFloat(value); input.putFloat(value)
            }
            input.flip()
            processor.queueInput(input)
            val output = processor.output.order(ByteOrder.nativeOrder()).asFloatBuffer()
            if (chunk >= frames / 441 / 2) while (output.hasRemaining()) { output.get(); peak = maxOf(peak, abs(output.get().toDouble())) }
        }
        return peak
    }

    @Test fun aCurveShapesItsBandAndThePreampKeepsTheBoostedBandAtItsLevel() {
        startFloat(eqItem("/m/cut.flac", curve(5 to -6.0)))
        assertEquals(0.25 * 0.501187, peakOf1kHz(), 0.0005)
        startFloat(eqItem("/m/boost.flac", curve(5 to 4.0)))
        assertEquals(0.25, peakOf1kHz(), 0.0005)
        val elsewhere = curve(2 to 4.0)
        startFloat(eqItem("/m/low.flac", elsewhere))
        val expected = 0.25 * 10.0.pow((PeakingEq.preampDb(elsewhere, 44_100.0) + PeakingEq.cascade(elsewhere, 44_100.0).sumOf { it.magnitudeDb(1_000.0, 44_100.0) }) / 20)
        assertEquals(expected, peakOf1kHz(), 0.0005)
    }

    @Test fun overlappingBoostsKeepNearFullScalePcmClean() {
        val boosted = EqCurve(List(EqBands.COUNT) { 4.0 })
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            val floats = encoding == C.ENCODING_PCM_FLOAT
            val rate = 44_100
            processor.stage(eqItem("/m/boosted.flac", boosted))
            processor.configure(AudioProcessor.AudioFormat(rate, 1, encoding))
            processor.flush()
            val pcm = ByteBuffer.allocateDirect(rate * if (floats) 4 else 2).order(ByteOrder.nativeOrder())
            repeat(rate) { frame ->
                val sample = 0.9 * sin(2 * PI * 8055 * frame / rate)
                if (floats) pcm.putFloat(sample.toFloat()) else pcm.putShort((sample * 32768).toInt().toShort())
            }
            pcm.flip()
            processor.queueInput(pcm)
            val output = processor.output
            var peak = 0.0
            repeat(rate) { frame ->
                val sample = if (floats) output.float.toDouble() else output.short / 32768.0
                if (frame >= rate / 2) peak = maxOf(peak, abs(sample))
            }
            assertEquals("Steady peak after EQ (encoding $encoding)", 0.9, peak, 0.015)
        }
    }

    @Test fun aBandAtOrNearNyquistLeavesPcmUnchanged() {
        val samples = shortArrayOf(16_384, -8_192, 4_096, -16_384)
        for (rate in listOf(32_000, 35_200)) {
            processor.stage(eqItem("/m/low-rate.flac", EqCurve.Flat.withBand(9, 12.0)))
            processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
            processor.flush()
            assertArrayEquals("PCM at $rate Hz", samples, process(*samples))
        }
    }

    @Test fun anEditReachesOnlyTheItemPlayingAndEndsWithIt() {
        startFloat(eqItem("/m/a.flac", curve(5 to -6.0)))
        val phase = intArrayOf(0)
        assertEquals(0.125, peakOf1kHz(phase = phase), 0.0005)
        curves["/m/other.flac"] = EqCurve.Flat
        assertEquals(0.125, peakOf1kHz(phase = phase), 0.0005)
        curves["/m/a.flac"] = curve(5 to -3.0)
        assertEquals(0.25 * 0.707946, peakOf1kHz(phase = phase), 0.0005)
        processor.flush() // a seek keeps the edit
        assertEquals(0.25 * 0.707946, peakOf1kHz(phase = phase), 0.0005)
        startFloat(eqItem("/m/b.flac", null))
        assertEquals(0.25, peakOf1kHz(phase = phase), 0.0005)
    }

    @Test fun zeroingAnotherBandKeepsTheBassFilterRunning() {
        val key = "/m/bass.flac"
        val bassAndTreble = curve(0 to -6.0, 9 to -0.5)
        val rate = 44_100
        startStream(eqItem(key, bassAndTreble))
        val signal = ShortArray(rate * 2) { sample ->
            (16_384 * sin(2 * PI * 31 * (sample / 2) / rate)).toInt().toShort()
        }
        process(*signal)

        curves[key] = bassAndTreble.withBand(9, 0.0)
        val decoded = process(*signal.copyOf(400))
        val expected = signal[399] * 10.0.pow(-6.0 / 20)

        assertEquals(expected, decoded.last().toDouble(), 150.0)
    }

    @Test fun turningTheEqualizerOffPlaysTheFileFlat() {
        startFloat(eqItem("/m/a.flac", curve(5 to -6.0)))
        processor.equalizerEnabled = false
        assertEquals(0.25, peakOf1kHz(), 0.0005)
    }

    @Test fun theOutgoingItemKeepsItsCurveUntilTheSinkSwitchesStreams() {
        startFloat(eqItem("/m/a.flac", curve(5 to -6.0)))
        val phase = intArrayOf(0)
        assertEquals(0.125, peakOf1kHz(phase = phase), 0.0005)
        processor.stage(eqItem("/m/b.flac", null))
        processor.configure(pcmFloat)
        assertEquals("outgoing tail keeps its curve", 0.125, peakOf1kHz(phase = phase), 0.0005)
        processor.flush()
        assertEquals(0.25, peakOf1kHz(phase = phase), 0.0005)
    }
}
