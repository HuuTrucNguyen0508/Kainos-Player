package com.universalmusic.player.data.local

import com.universalmusic.player.data.equalizer.EqCatalog
import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.domain.playback.AutoEq
import com.universalmusic.player.domain.playback.EqBands
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/** Measures one file's power per [EqBands] band in dB; null when it cannot (unreadable, silent). */
fun interface LocalEqAnalyzer {
    suspend fun bandLevels(subject: LoudnessSubject): List<Double>?
}

/** ffmpeg on the desktop; null on Android, which plays the curves the PC sends over Home sync. */
expect fun createLocalEqAnalyzer(): LocalEqAnalyzer?

/**
 * Welch's power spectrum of mono PCM, summed per octave band: Hann-windowed [FFT_SIZE]-point
 * frames at 50% overlap, fed in chunks of any length.
 */
class OctaveSpectrum(private val sampleRate: Int) {
    private val window = DoubleArray(FFT_SIZE) { 0.5 - 0.5 * cos(2 * PI * it / FFT_SIZE) }
    private val pending = DoubleArray(FFT_SIZE)
    private var filled = 0
    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val bandOfBin = IntArray(FFT_SIZE / 2 + 1) { bin ->
        val hz = bin.toDouble() * sampleRate / FFT_SIZE
        (0 until EqBands.COUNT).firstOrNull { hz >= EqBands.lowerEdgeHz(it) && hz < EqBands.upperEdgeHz(it) } ?: -1
    }
    private val power = DoubleArray(EqBands.COUNT)
    var frames = 0
        private set

    fun add(samples: FloatArray, count: Int = samples.size) {
        for (index in 0 until count) {
            pending[filled++] = samples[index].toDouble()
            if (filled == FFT_SIZE) {
                analyseFrame()
                pending.copyInto(pending, 0, HOP, FFT_SIZE)
                filled = FFT_SIZE - HOP
            }
        }
    }

    /** Power per band in dB (-∞ for a band with none); null when no full frame arrived or all was silence. */
    fun bandLevelsDb(): List<Double>? {
        if (frames == 0 || power.all { it <= 0.0 }) return null
        return power.map { if (it > 0) 10 * log10(it / frames) else Double.NEGATIVE_INFINITY }
    }

    private fun analyseFrame() {
        for (i in 0 until FFT_SIZE) { re[i] = pending[i] * window[i]; im[i] = 0.0 }
        fft(re, im)
        for (bin in 1..FFT_SIZE / 2) {
            val band = bandOfBin[bin]
            if (band >= 0) power[band] += re[bin] * re[bin] + im[bin] * im[bin]
        }
        frames++
    }

    companion object {
        const val FFT_SIZE = 4096
        const val HOP = FFT_SIZE / 2

        private val cosTable = DoubleArray(FFT_SIZE / 2) { cos(-2 * PI * it / FFT_SIZE) }
        private val sinTable = DoubleArray(FFT_SIZE / 2) { sin(-2 * PI * it / FFT_SIZE) }

        /** In-place radix-2 FFT of [FFT_SIZE] points. */
        internal fun fft(re: DoubleArray, im: DoubleArray) {
            val n = FFT_SIZE
            require(re.size == n && im.size == n)
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    re[i] = re[j].also { re[j] = re[i] }
                    im[i] = im[j].also { im[j] = im[i] }
                }
            }
            var length = 2
            while (length <= n) {
                val half = length / 2
                val step = n / length
                for (start in 0 until n step length) {
                    for (k in 0 until half) {
                        val wr = cosTable[k * step]; val wi = sinTable[k * step]
                        val a = start + k; val b = a + half
                        val tr = re[b] * wr - im[b] * wi
                        val ti = re[b] * wi + im[b] * wr
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                    }
                }
                length = length shl 1
            }
        }
    }
}

/**
 * Background pass after each scan: analyses every local file whose path, size or modification time
 * changed since its last analysis, one at a time and cancellable, and stores its auto curve (none
 * for a file it could not read, which is then not retried until it changes). Edits are kept.
 */
class LocalEqPass(
    private val analyzer: LocalEqAnalyzer?,
    private val catalog: EqCatalog,
) {
    private val analysisLock = Mutex()

    /** Returns how many files it analysed. */
    suspend fun run(subjects: List<LoudnessSubject>): Int = analysisLock.withLock {
        val analyzer = analyzer ?: return@withLock 0
        val pending = subjects.filter { catalog.stored(it.location)?.measuredFor(it) != true }
        val started = currentTimeMillis()
        val batch = mutableListOf<StoredEq>()
        for (subject in pending) {
            currentCoroutineContext().ensureActive()
            val levels = runCatching { analyzer.bandLevels(subject) }
                .getOrElse { if (it is CancellationException) throw it else null }
            currentCoroutineContext().ensureActive()
            val existing = catalog.stored(subject.location)?.eq ?: TrackEq()
            batch += StoredEq(
                location = subject.location,
                contentLength = subject.contentLength,
                fileModifiedMs = subject.fileModifiedMs,
                autoOrigin = EqOrigin.MEASURED,
                eq = existing.copy(auto = levels?.let(AutoEq::curve)),
            )
            if (batch.size >= PERSIST_EVERY) {
                catalog.record(batch.toList())
                batch.clear()
            }
        }
        catalog.record(batch)
        if (pending.isNotEmpty()) {
            PlaybackTrace.log("Equalizer", "analysed=${pending.size} of ${subjects.size} in ${currentTimeMillis() - started} ms")
        }
        pending.size
    }

    private companion object {
        const val PERSIST_EVERY = 20
    }
}
