package com.universalmusic.player.data.local

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** A tempo and how much the music really repeats at it, 0..1. */
internal data class TempoEstimate(val bpm: Double, val confidence: Double)

/**
 * Tempo and onsets of mono PCM. Each frame's onset strength is its spectral flux: how much the
 * compressed level rose, averaged over log-spaced bands. Tempo comes from the autocorrelation of
 * that envelope, averaged over overlapping 12 s stretches rather than taken once over the file,
 * so memory does not grow with the length and a tempo that drifts a little is not smeared away.
 */
internal class OnsetAnalysis(sampleRate: Int) {
    private val frameSize = powerOfTwoNear(sampleRate * FRAME_SECONDS)
    private val hop = frameSize / 4
    private val framesPerSecond = sampleRate.toDouble() / hop

    private val window = DoubleArray(frameSize) { 0.5 - 0.5 * cos(2 * PI * it / frameSize) }
    /** Makes a full-scale sine measure 1. */
    private val powerScale = 1.0 / (frameSize / 4.0).pow(2)
    private val fft = Fft(frameSize)
    private val pending = DoubleArray(frameSize)
    private var filled = 0
    private val re = DoubleArray(frameSize)
    private val im = DoubleArray(frameSize)

    private val bandEdges = bandEdges(sampleRate, frameSize)
    private val bands = bandEdges.size - 1
    /** Band levels of the last [RISE_FRAMES] frames, oldest overwritten first. */
    private val history = Array(RISE_FRAMES) { DoubleArray(bands) }
    private var frames = 0

    private val stretch = DoubleArray((framesPerSecond * STRETCH_SECONDS).roundToInt())
    private var stretchFilled = 0
    private val maxLag = (framesPerSecond * 60 / MIN_BPM * BEAT_WEIGHTS.size).toInt() + 3
    private val correlation = DoubleArray(maxLag + 1)
    private var longestLag = 0
    private var stretches = 0

    private val onsets = OnsetCounter(framesPerSecond)

    fun add(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            pending[filled++] = samples[index].toDouble()
            if (filled == frameSize) {
                addFlux(flux())
                pending.copyInto(pending, 0, hop, frameSize)
                filled = frameSize - hop
            }
        }
    }

    private fun flux(): Double {
        for (i in 0 until frameSize) { re[i] = pending[i] * window[i]; im[i] = 0.0 }
        fft.transform(re, im)
        val slot = history[frames % RISE_FRAMES]
        var rise = 0.0
        for (band in 0 until bands) {
            var power = 0.0
            for (bin in bandEdges[band] until bandEdges[band + 1]) power += re[bin] * re[bin] + im[bin] * im[bin]
            // Compressed, so a soft hi-hat counts beside a kick, but nothing below about -60 dBFS does.
            val level = ln(1 + power * powerScale * COMPRESSION)
            if (frames >= RISE_FRAMES && level > slot[band]) rise += level - slot[band]
            slot[band] = level
        }
        frames++
        return rise / bands
    }

    private fun addFlux(flux: Double) {
        onsets.add(flux)
        stretch[stretchFilled++] = flux
        if (stretchFilled == stretch.size) {
            correlate(stretchFilled)
            val keep = stretch.size / 2
            stretch.copyInto(stretch, 0, stretch.size - keep, stretch.size)
            stretchFilled = keep
        }
    }

    /** Adds one stretch's normalised autocorrelation; a quiet passage counts as much as a loud one. */
    private fun correlate(length: Int) {
        val detrended = removeLocalMean(stretch, length, (framesPerSecond * TREND_SECONDS).roundToInt())
        val energy = detrended.sumOf { it * it } / length
        if (energy < SILENT_FLUX_ENERGY) return
        // Longer lags of a short stretch overlap too little to mean anything.
        longestLag = minOf(maxLag, length * 3 / 4)
        for (lag in 0..longestLag) {
            var sum = 0.0
            for (i in 0 until length - lag) sum += detrended[i] * detrended[i + lag]
            correlation[lag] += sum / (length - lag) / energy
        }
        stretches++
    }

    /** Null for music without a steady pulse, and for less than [SHORTEST_STRETCH_SECONDS] of it. */
    fun tempo(): TempoEstimate? {
        // A file shorter than one stretch is judged by what there is of it.
        if (stretches == 0 && stretchFilled >= framesPerSecond * SHORTEST_STRETCH_SECONDS) correlate(stretchFilled)
        if (stretches == 0) return null
        var best: Double? = null
        var bestScore = 0.0
        for (step in 0..((MAX_BPM - MIN_BPM) * BPM_STEPS).roundToInt()) {
            val bpm = MIN_BPM + step.toDouble() / BPM_STEPS
            val beat = framesPerSecond * 60 / bpm
            val score = (pulseAt(beat) + HALF_BEAT_WEIGHT * maxOf(0.0, correlationAt(beat / 2))) *
                exp(-0.5 * (log2(bpm / USUAL_BPM) / USUAL_SPREAD_OCTAVES).pow(2))
            if (score > bestScore) { bestScore = score; best = bpm }
        }
        val bpm = best ?: return null
        val pulse = pulseAt(framesPerSecond * 60 / bpm)
        val confidence = ((pulse - NO_PULSE) / (CLEAR_PULSE - NO_PULSE)).coerceIn(0.0, 1.0)
        return if (confidence > 0) TempoEstimate(bpm, confidence) else null
    }

    /** How well the envelope repeats after one to four beats of [beat] frames; 1 for a perfect loop. */
    private fun pulseAt(beat: Double): Double {
        var sum = 0.0
        var weights = 0.0
        BEAT_WEIGHTS.forEachIndexed { index, weight ->
            val lag = beat * (index + 1)
            if (lag + 2 > longestLag) return@forEachIndexed
            sum += weight * correlationAt(lag)
            weights += weight
        }
        return if (weights > 0) sum / weights else 0.0
    }

    /** Cubic interpolation: at 174 BPM a whole frame of lag is already 6 BPM. */
    private fun correlationAt(lag: Double): Double {
        val i = lag.toInt().coerceIn(1, maxLag - 2)
        val f = lag - i
        val a = correlation[i - 1]; val b = correlation[i]; val c = correlation[i + 1]; val d = correlation[i + 2]
        return (b + 0.5 * f * (c - a + f * (2 * a - 5 * b + 4 * c - d + f * (3 * (b - c) + d - a)))) / stretches
    }

    /** Onsets per second. */
    fun onsetRate(): Double = if (frames == 0) 0.0 else onsets.count * framesPerSecond / frames

    private fun removeLocalMean(values: DoubleArray, length: Int, reach: Int): DoubleArray {
        val sums = DoubleArray(length + 1)
        for (i in 0 until length) sums[i + 1] = sums[i] + values[i]
        return DoubleArray(length) { i ->
            val from = maxOf(0, i - reach)
            val to = minOf(length, i + reach + 1)
            values[i] - (sums[to] - sums[from]) / (to - from)
        }
    }

    private companion object {
        const val MIN_BPM = 60.0
        const val MAX_BPM = 200.0
        const val BPM_STEPS = 10

        /** Correlation after one, two, three and four beats. The bar's own length says less than the beat. */
        val BEAT_WEIGHTS = doubleArrayOf(2.0, 1.0, 0.5, 0.5)
        /** Eighth notes between the beats speak for a tempo; without this, dotted rhythms win at two thirds of it. */
        const val HALF_BEAT_WEIGHT = 0.15

        /** Which of a tempo and its double or half is meant is settled by what is usual. */
        const val USUAL_BPM = 140.0
        const val USUAL_SPREAD_OCTAVES = 1.15

        /**
         * The pulse of rubato piano (0.06) and of plain pop (0.4 to 0.7). Confidence 0.5 is a pulse of
         * 0.3: above it, the two halves of a song gave the same tempo, or its double, in nearly every
         * library file tried.
         */
        const val NO_PULSE = 0.1
        const val CLEAR_PULSE = 0.5

        const val FRAME_SECONDS = 0.046
        const val STRETCH_SECONDS = 12.0
        const val SHORTEST_STRETCH_SECONDS = 4.0
        const val TREND_SECONDS = 0.4
        const val RISE_FRAMES = 2
        const val COMPRESSION = 1e4
        const val SILENT_FLUX_ENERGY = 1e-6
        const val BANDS = 32
        const val LOWEST_HZ = 40.0
        const val HIGHEST_HZ = 10_000.0

        fun powerOfTwoNear(value: Double): Int {
            var size = 2
            while (size * 1.5 < value) size *= 2
            return size
        }

        /** Bin edges of log-spaced bands, each at least one bin wide. */
        fun bandEdges(sampleRate: Int, frameSize: Int): IntArray {
            val top = minOf(HIGHEST_HZ, sampleRate / 2.0)
            val edges = (0..BANDS).map { (LOWEST_HZ * (top / LOWEST_HZ).pow(it.toDouble() / BANDS) * frameSize / sampleRate).roundToInt().coerceAtLeast(1) }
            return edges.distinct().toIntArray()
        }
    }
}

/** Counts flux peaks that stand clearly above the half second around them, seeing one frame at a time. */
private class OnsetCounter(framesPerSecond: Double) {
    private val reach = (framesPerSecond * 0.5).roundToInt()
    private val peakReach = (framesPerSecond * 0.035).roundToInt().coerceAtLeast(1)
    private val gap = (framesPerSecond * 0.06).roundToInt()
    private val ring = DoubleArray(2 * reach + 1)
    private var seen = 0
    private var sum = 0.0
    private var lastOnset = -1_000_000
    var count = 0
        private set

    fun add(flux: Double) {
        val slot = seen % ring.size
        sum += flux - ring[slot]
        ring[slot] = flux
        seen++
        val centre = seen - 1 - reach
        if (centre < 0) return
        val value = at(centre)
        val mean = sum / minOf(seen, ring.size)
        if (value < mean * RATIO + FLOOR || centre - lastOnset < gap) return
        for (offset in 1..peakReach) if (at(centre + offset) > value || (centre - offset >= 0 && at(centre - offset) > value)) return
        lastOnset = centre
        count++
    }

    private fun at(frame: Int) = ring[frame % ring.size]

    private companion object {
        const val RATIO = 2.0
        /** Keeps the ripple of steady noise from counting. */
        const val FLOOR = 0.06
    }
}
