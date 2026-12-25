package com.universalmusic.player.data.local

import com.universalmusic.player.data.feature.TrackFeatures
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackFeatureExtractorTest {
    private val rate = 22_050

    private fun signal(seconds: Double, sample: (Double) -> Double) =
        FloatArray((seconds * rate).toInt()) { sample(it.toDouble() / rate).toFloat() }

    private fun sine(hz: Double, seconds: Double = 5.0, amplitude: Double = 0.5) = signal(seconds) { amplitude * sin(2 * PI * hz * it) }

    /** A 40 ms decaying blip on every beat. */
    private fun clicks(bpm: Double, seconds: Double) = signal(seconds) { t ->
        val since = t % (60 / bpm)
        if (since < 0.04) 0.8 * sin(2 * PI * 1_000 * since) * exp(-60 * since) else 0.0
    }

    private fun noise(seconds: Double, amplitude: Double = 0.3) = Random(5).let { random -> signal(seconds) { amplitude * (2 * random.nextDouble() - 1) } }

    private fun extract(samples: FloatArray, chunk: Int = 16_384): TrackFeatures? {
        val extractor = TrackFeatureExtractor(rate)
        var from = 0
        while (from < samples.size) {
            val to = minOf(from + chunk, samples.size)
            extractor.add(samples.copyOfRange(from, to))
            from = to
        }
        return extractor.features()
    }

    @Test fun clickTracksGiveTheirTempoAndNotItsDoubleOrHalf() {
        for (bpm in listOf(70.0, 100.0, 128.0, 174.0)) {
            val features = assertNotNull(extract(clicks(bpm, 40.0)))
            assertEquals(bpm, assertNotNull(features.bpm), 0.5)
            assertTrue(features.bpmConfidence > 0.9, "$bpm: ${features.bpmConfidence}")
            assertEquals(bpm / 60, features.onsetRate, 0.1, "onsets at $bpm")
        }
    }

    @Test fun aTrackShorterThanOneStretchStillHasATempo() {
        assertEquals(120.0, assertNotNull(extract(clicks(120.0, 8.0))?.bpm), 1.5)
        assertNull(extract(clicks(120.0, 2.0))?.bpm, "two seconds say nothing")
    }

    @Test fun soundWithoutAPulseHasNoConfidentTempo() {
        for ((name, samples) in listOf("noise" to noise(40.0), "a held tone" to sine(440.0, 40.0))) {
            val features = assertNotNull(extract(samples))
            assertTrue(features.bpmConfidence < 0.2, "$name: ${features.bpm} at ${features.bpmConfidence}")
            assertTrue(features.onsetRate < 0.5, "$name: ${features.onsetRate} onsets/s")
            if (features.bpm == null) assertEquals(0.0, features.bpmConfidence)
        }
    }

    @Test fun chunkSizesDoNotChangeTheResult() {
        val music = clicks(128.0, 20.0).also { clicks -> noise(20.0, 0.02).forEachIndexed { i, n -> clicks[i] += n } }
        val whole = extract(music, music.size)
        assertEquals(whole, extract(music, 1_237))
        assertEquals(whole, extract(music, 1))
    }

    @Test fun energyIsTheMeanLevel() {
        assertEquals(20 * log10(0.5) - 3.01, assertNotNull(extract(sine(1_000.0))).energyDb, 0.05)
    }

    @Test fun dynamicsAreTheSpreadBetweenQuietAndLoudPassagesButNotSilence() {
        val steady = assertNotNull(extract(sine(500.0, 60.0)))
        assertEquals(0.0, steady.dynamicsDb, 0.2)
        val twoLevels = assertNotNull(extract(signal(60.0) { t -> (if (t < 30) 0.5 else 0.158) * sin(2 * PI * 500 * t) }))
        assertEquals(10.0, twoLevels.dynamicsDb, 0.3)
        val withSilence = assertNotNull(extract(signal(60.0) { t -> if (t in 20.0..40.0) 0.0 else 0.5 * sin(2 * PI * 500 * t) }))
        assertTrue(withSilence.dynamicsDb < 5, "a pause is not dynamics: ${withSilence.dynamicsDb}")
    }

    @Test fun aToneLandsInItsBandAndTheBandAboveNyquistStaysNeutral() {
        for ((band, hz) in listOf(2 to 125.0, 5 to 1_000.0, 8 to 8_000.0)) {
            val bands = assertNotNull(extract(sine(hz))).bands
            assertEquals(10, bands.size)
            assertEquals(band, bands.indexOf(bands.max()), "$hz Hz: $bands")
            assertEquals(0.0, bands[9])
            assertEquals(0.0, bands.average(), 1e-9)
            assertTrue(bands.max() - bands.min() <= TrackFeatureExtractor.BAND_RANGE_DB + 1e-9)
        }
    }

    @Test fun loudnessDoesNotChangeTheRelativeSpectrum() {
        val quiet = assertNotNull(extract(noise(10.0, 0.05))).bands
        val loud = assertNotNull(extract(noise(10.0, 0.8))).bands
        quiet.zip(loud).forEach { (a, b) -> assertEquals(a, b, 0.01) }
    }

    @Test fun theWaveformFollowsTheWholeFileWhateverItsLength() {
        for (seconds in listOf(0.3, 7.0, 95.3)) {
            // Rises over the file, with one full-scale hit three quarters in.
            val rising = signal(seconds) { t -> (0.2 + 0.4 * t / seconds) * sin(2 * PI * 2_000 * t) }
            rising[(rising.size * 0.755).toInt()] = 1f
            val bars = assertNotNull(extract(rising)).waveform.bars
            assertEquals(255, bars[(0.755 * 64).toInt()], "$seconds s")
            bars.forEachIndexed { bar, level ->
                if (bar != 48) assertEquals(255 * (0.2 + 0.4 * (bar + 1) / 64), level.toDouble(), 4.0, "$seconds s, bar $bar")
            }
        }
    }

    @Test fun silenceAndTooLittleAudioHaveNoFeatures() {
        assertNull(extract(FloatArray(rate * 5)))
        assertNull(extract(sine(440.0, 0.1)))
        assertNull(TrackFeatureExtractor(rate).features())
    }

    @Test fun brokenSamplesAreReadAsSilence() {
        val samples = clicks(100.0, 20.0)
        samples[1_000] = Float.NaN
        samples[2_000] = Float.POSITIVE_INFINITY
        val features = assertNotNull(extract(samples))
        assertEquals(100.0, assertNotNull(features.bpm), 0.5)
        assertTrue(features.energyDb.isFinite() && features.bands.all { it.isFinite() })
    }

    @Test fun theFftFindsASineAtAnySize() {
        for (size in listOf(8, 1_024, 4_096)) {
            val re = DoubleArray(size) { sin(2 * PI * 3 * it / size) }
            val im = DoubleArray(size)
            Fft(size).transform(re, im)
            val power = List(size / 2) { re[it].pow(2) + im[it].pow(2) }
            assertEquals(3, power.indexOf(power.max()))
            assertEquals((size / 2.0).pow(2), power[3], abs(power[3]) * 1e-9)
        }
    }
}
