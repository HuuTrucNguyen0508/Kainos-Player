package com.universalmusic.player.data.local

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.domain.playback.EqBands
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Measures [TrackFeatures] from mono float PCM fed in chunks of any length, in one pass and in
 * memory that does not grow with the file.
 */
class TrackFeatureExtractor(private val sampleRate: Int) {
    private val spectrum = OctaveSpectrum(sampleRate)
    private val onsets = OnsetAnalysis(sampleRate)
    private val levels = LevelStats(sampleRate)
    private val waveform = WaveformBuilder()

    /** Samples fed so far. */
    var samples = 0L
        private set

    fun add(chunk: FloatArray, count: Int = chunk.size) {
        val clean = if ((0 until count).all { chunk[it].isFinite() }) chunk
            else FloatArray(count) { if (chunk[it].isFinite()) chunk[it] else 0f }
        spectrum.add(clean, count)
        onsets.add(clean, count)
        levels.add(clean, count)
        waveform.add(clean, count)
        samples += count
    }

    /** Null for silence and for less audio than one spectrum frame. */
    fun features(): TrackFeatures? {
        val bands = spectrum.bandLevelsDb() ?: return null
        val waveform = waveform.build() ?: return null
        val tempo = onsets.tempo()
        return TrackFeatures(
            bpm = tempo?.bpm,
            bpmConfidence = tempo?.confidence ?: 0.0,
            energyDb = levels.energyDb(),
            dynamicsDb = levels.dynamicsDb(),
            onsetRate = onsets.onsetRate(),
            bands = relativeBands(bands, sampleRate),
            waveform = waveform,
        )
    }

    internal companion object {
        /** Codecs and resamplers leave bands that far down with rounding noise, not music. */
        const val BAND_RANGE_DB = 60.0

        /**
         * Band levels against their own mean. A band whose range starts above the Nyquist frequency
         * cannot be measured: at 22,050 Hz that is the top one, 11.3 to 22.6 kHz. It is left out of the
         * mean and reported as 0, the mean itself. So the mean stays 0 and the band is the same for
         * every file, which means it never moves two songs apart. The 8 kHz band only loses its last
         * 3 %, equally for every file.
         */
        fun relativeBands(levelsDb: List<Double>, sampleRate: Int): List<Double> {
            val measurable = levelsDb.indices.filter { EqBands.lowerEdgeHz(it) < sampleRate / 2.0 }
            val floor = measurable.maxOf { levelsDb[it] } - BAND_RANGE_DB
            val floored = measurable.associateWith { maxOf(levelsDb[it], floor) }
            val mean = floored.values.average()
            return levelsDb.indices.map { band -> floored[band]?.let { it - mean } ?: 0.0 }
        }
    }
}

/**
 * Mean level, and the spread of the short-term one. The spread follows EBU Tech 3342 without its
 * frequency weighting: levels of 3 s stretches, one per second, with silence and anything 20 dB
 * below the mean left out, so a fade-out or a pause does not make a flat song look dynamic.
 */
internal class LevelStats(private val sampleRate: Int) {
    private var total = 0.0
    private var samples = 0L
    private var second = 0.0
    private var secondFilled = 0
    private val recent = DoubleArray(STRETCH_SECONDS)
    private var seconds = 0
    /** How many stretches had each level, in steps of [STEP_DB] up from [LOWEST_DB]. */
    private val histogram = IntArray(((HIGHEST_DB - LOWEST_DB) / STEP_DB).roundToInt() + 1)

    fun add(chunk: FloatArray, count: Int) {
        for (index in 0 until count) {
            val power = chunk[index].toDouble().pow(2)
            total += power
            second += power
            if (++secondFilled == sampleRate) {
                recent[seconds++ % STRETCH_SECONDS] = second / sampleRate
                second = 0.0
                secondFilled = 0
                if (seconds >= STRETCH_SECONDS) histogram[step(decibels(recent.average()))]++
            }
        }
        samples += count
    }

    fun energyDb(): Double = if (samples == 0L) LOWEST_DB else decibels(total / samples)

    /** 0 for a file with fewer than two stretches. */
    fun dynamicsDb(): Double {
        val audible = step(SILENCE_DB) until histogram.size
        val count = audible.sumOf { histogram[it] }
        if (count < 2) return 0.0
        val mean = audible.sumOf { histogram[it] * 10.0.pow(level(it) / 10) } / count
        val counted = maxOf(audible.first, step(decibels(mean) - RELATIVE_GATE_DB)) until histogram.size
        return percentile(counted, 0.95) - percentile(counted, 0.10)
    }

    private fun percentile(steps: IntRange, fraction: Double): Double {
        val rank = fraction * (steps.sumOf { histogram[it] } - 1)
        var below = 0
        return level(steps.first { step -> below += histogram[step]; below > rank })
    }

    private fun decibels(power: Double) = if (power > 0) (10 * log10(power)).coerceIn(LOWEST_DB, HIGHEST_DB) else LOWEST_DB
    private fun step(db: Double) = ((db - LOWEST_DB) / STEP_DB).roundToInt().coerceIn(histogram.indices)
    private fun level(step: Int) = LOWEST_DB + step * STEP_DB

    private companion object {
        const val STRETCH_SECONDS = 3
        const val STEP_DB = 0.1
        const val LOWEST_DB = -100.0
        const val HIGHEST_DB = 20.0
        const val SILENCE_DB = -70.0
        const val RELATIVE_GATE_DB = 20.0
    }
}

/**
 * Peaks of a stream whose length is known only at its end: [CELLS] cells that start one sample wide
 * and, whenever they are full, merge in pairs to hold twice as many samples each. At the end at
 * least half are filled, so a bar's edge is off by at most a sixty-fourth of its width.
 */
internal class WaveformBuilder {
    private val peaks = FloatArray(CELLS)
    private var width = 1L
    private var cell = 0
    private var inCell = 0L
    private var samples = 0L

    fun add(chunk: FloatArray, count: Int) {
        for (index in 0 until count) {
            if (cell == CELLS) merge()
            peaks[cell] = maxOf(peaks[cell], abs(chunk[index]))
            if (++inCell == width) { cell++; inCell = 0 }
        }
        samples += count
    }

    private fun merge() {
        for (i in 0 until CELLS / 2) peaks[i] = maxOf(peaks[2 * i], peaks[2 * i + 1])
        peaks.fill(0f, CELLS / 2, CELLS)
        cell = CELLS / 2
        width *= 2
    }

    /** Null for silence and for fewer samples than bars. */
    fun build(): Waveform? {
        if (samples < Waveform.BARS) return null
        val bars = FloatArray(Waveform.BARS)
        for (i in 0 until if (inCell > 0) cell + 1 else cell) {
            val end = minOf((i + 1) * width, samples)
            val bar = ((i * width + end) * Waveform.BARS / (2 * samples)).toInt()
            bars[bar] = maxOf(bars[bar], peaks[i])
        }
        val loudest = bars.max()
        if (loudest <= 0f) return null
        return Waveform.of(bars.map { (it / loudest * 255).roundToInt() })
    }

    private companion object {
        const val CELLS = 4096
    }
}
