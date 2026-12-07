package com.universalmusic.player.domain.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

/** The ten ISO octave bands every per-track curve has one gain for. */
object EqBands {
    val centresHz: List<Double> = listOf(31.25, 62.5, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0)
    val COUNT: Int = centresHz.size

    /** Each band spans half an octave either side of its centre, so the ten bands tile the spectrum. */
    fun lowerEdgeHz(band: Int): Double = centresHz[band] / sqrt(2.0)
    fun upperEdgeHz(band: Int): Double = centresHz[band] * sqrt(2.0)

    fun label(band: Int): String {
        val hz = centresHz[band]
        return if (hz >= 1_000) "${(hz / 1_000).roundToLong()}k" else hz.roundToLong().toString()
    }
}

/**
 * One gain in dB per [EqBands] band, each a multiple of 0.5 dB within ±[MAX_GAIN_DB]. Build one
 * from arbitrary numbers with [EqCurve.rounded].
 */
data class EqCurve(val gainsDb: List<Double>) {
    init {
        require(gainsDb.size == EqBands.COUNT) { "An EQ curve has ${EqBands.COUNT} bands, not ${gainsDb.size}" }
        require(gainsDb.all { abs(it) <= MAX_GAIN_DB && it * 2 == (it * 2).roundToLong().toDouble() }) {
            "EQ gains are multiples of 0.5 dB within ±$MAX_GAIN_DB dB: $gainsDb"
        }
    }

    val isFlat: Boolean get() = gainsDb.all { it == 0.0 }

    fun withBand(band: Int, gainDb: Double): EqCurve = rounded(gainsDb.toMutableList().also { it[band] = gainDb })

    /** `v1:` then the ten gains, the form `track_eq` and Home sync carry. */
    fun encode(): String = "v1:" + gainsDb.joinToString(",") { gain ->
        val halves = (gain * 2).roundToLong()
        if (halves % 2 == 0L) (halves / 2).toString() else "${halves / 2.0}"
    }

    companion object {
        const val MAX_GAIN_DB = 12.0
        val Flat = EqCurve(List(EqBands.COUNT) { 0.0 })

        /** Rounds each gain to 0.5 dB and clamps it to ±[MAX_GAIN_DB]. */
        fun rounded(gainsDb: List<Double>): EqCurve =
            EqCurve(gainsDb.map { gain -> (gain.coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB) * 2).roundToLong() / 2.0 })

        /** The inverse of [encode]; null for anything else. */
        fun parse(text: String?): EqCurve? {
            val body = text?.removePrefix("v1:")?.takeIf { it != text } ?: return null
            // Adding 0.0 turns a parsed -0 into 0, so equal curves compare equal.
            val gains = body.split(',').map { (it.toDoubleOrNull() ?: return null) + 0.0 }
            return runCatching { EqCurve(gains) }.getOrNull()
        }
    }
}

/**
 * One file's equalizer: [auto] is the curve analysis made for it, [custom] the user's own. The
 * applied curve is [custom] when set, else [auto]. [customEditedAtMs] stamps the last edit,
 * including a reset to auto (custom null with a stamp), so the newest edit wins across devices.
 */
data class TrackEq(
    val auto: EqCurve? = null,
    val custom: EqCurve? = null,
    val customEditedAtMs: Long? = null,
) {
    val applied: EqCurve? get() = custom ?: auto
}

/** The applied curve by playback location (a path, `file:` URI or content URI); null when the file has none. */
fun interface EqualizerLookup {
    fun equalizerOf(location: String): EqCurve?

    companion object {
        val None = EqualizerLookup { null }
    }
}

/**
 * Turns a file's measured octave-band levels into a gentle correction toward a long-term average
 * music spectrum: half the difference, smoothed across neighbours, clamped, and never boosting a
 * band the file has (nearly) no content in.
 */
object AutoEq {
    /** Relative level per band, 31 Hz to 16 kHz, of a long-term average music spectrum. */
    val TARGET_DB: List<Double> = listOf(-2.0, 0.0, 0.0, -1.0, -3.0, -5.0, -7.5, -10.0, -13.0, -19.0)

    /** The mid bands (125 Hz to 4 kHz) set the file's overall level against the target. */
    private val ALIGNMENT_BANDS = 2..7
    private const val STRENGTH = 0.5
    private const val MAX_CUT_DB = -6.0
    private const val MAX_BOOST_DB = 4.0
    private const val SUB_BASS_MAX_BOOST_DB = 2.0

    /** A band this far below the loudest one is empty (an MP3's low-pass, a mono-era recording). */
    const val EMPTY_BAND_DB = 45.0

    /** [bandLevelsDb] is the power per band in dB, any reference; -∞ marks a band with no energy. */
    fun curve(bandLevelsDb: List<Double>): EqCurve {
        require(bandLevelsDb.size == EqBands.COUNT)
        val loudest = bandLevelsDb.filter { it.isFinite() }.maxOrNull() ?: return EqCurve.Flat
        val empty = bandLevelsDb.map { !it.isFinite() || it < loudest - EMPTY_BAND_DB }
        val offset = ALIGNMENT_BANDS.filterNot { empty[it] }.map { bandLevelsDb[it] - TARGET_DB[it] }
            .takeIf { it.isNotEmpty() }?.average() ?: return EqCurve.Flat
        // An empty band contributes no correction, so its huge raw gap cannot leak into neighbours.
        val raw = List(EqBands.COUNT) { band ->
            if (empty[band]) 0.0 else STRENGTH * (TARGET_DB[band] - (bandLevelsDb[band] - offset))
        }
        val smoothed = List(EqBands.COUNT) { band ->
            var sum = 0.5 * raw[band]
            var weight = 0.5
            if (band > 0) { sum += 0.25 * raw[band - 1]; weight += 0.25 }
            if (band < EqBands.COUNT - 1) { sum += 0.25 * raw[band + 1]; weight += 0.25 }
            sum / weight
        }
        return EqCurve.rounded(smoothed.mapIndexed { band, gain ->
            val ceiling = when {
                empty[band] -> 0.0
                band == 0 -> SUB_BASS_MAX_BOOST_DB
                else -> MAX_BOOST_DB
            }
            gain.coerceIn(MAX_CUT_DB, ceiling)
        })
    }
}

/** Normalised biquad coefficients (a0 = 1) in direct form. */
data class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    /** Magnitude response in dB at [frequencyHz]. */
    fun magnitudeDb(frequencyHz: Double, sampleRate: Double): Double {
        val w = 2 * PI * frequencyHz / sampleRate
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val numRe = b0 + b1 * c1 + b2 * c2
        val numIm = -(b1 * s1 + b2 * s2)
        val denRe = 1 + a1 * c1 + a2 * c2
        val denIm = -(a1 * s1 + a2 * s2)
        return 10 * log10((numRe * numRe + numIm * numIm) / (denRe * denRe + denIm * denIm))
    }

    companion object {
        val Identity = Biquad(1.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * RBJ peaking filters, one octave wide, as ffmpeg's `equalizer=t=o:w=1` builds them (bandwidth
 * pre-warped, so Q ≈ 1.414 at low frequencies), so the phone and the desktop shape a curve alike.
 */
object PeakingEq {
    const val BANDWIDTH_OCTAVES = 1.0

    /** A band whose centre is this close to Nyquist is left out, as a peaking filter there is ill-formed. */
    private const val MAX_CENTRE_OF_SAMPLE_RATE = 0.45

    fun supportsCentre(centreHz: Double, sampleRate: Double): Boolean =
        centreHz < MAX_CENTRE_OF_SAMPLE_RATE * sampleRate

    fun design(centreHz: Double, gainDb: Double, sampleRate: Double): Biquad {
        if (gainDb == 0.0 || !supportsCentre(centreHz, sampleRate)) return Biquad.Identity
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * centreHz / sampleRate
        val alpha = sin(w0) * sinh(ln(2.0) / 2 * BANDWIDTH_OCTAVES * w0 / sin(w0))
        val cosW0 = cos(w0)
        val a0 = 1 + alpha / a
        return Biquad(
            b0 = (1 + alpha * a) / a0,
            b1 = -2 * cosW0 / a0,
            b2 = (1 - alpha * a) / a0,
            a1 = -2 * cosW0 / a0,
            a2 = (1 - alpha / a) / a0,
        )
    }

    /** Attenuates the input by the peak boost of the combined filters at the playback rate. */
    fun preampDb(curve: EqCurve, sampleRate: Double): Double {
        val filters = cascade(curve, sampleRate).filter { it != Biquad.Identity }
        if (filters.isEmpty() || curve.gainsDb.none { it > 0.0 }) return 0.0
        fun response(hz: Double) = filters.sumOf { it.magnitudeDb(hz, sampleRate) }
        val centres = EqBands.centresHz.filter { it < sampleRate / 2 }
        var peak = centres.maxOf(::response).coerceAtLeast(0.0)
        if (filters.size == 1) return -peak
        val low = minOf(1.0, sampleRate / 4)
        val ratio = (sampleRate / (2 * low)).pow(1.0 / 2048)
        var hz = low
        repeat(2048) {
            peak = maxOf(peak, response(hz))
            hz *= ratio
        }
        // Round up to a hundredth of a dB to cover peaks between grid points.
        return -ceil(peak * 100) / 100
    }

    /** One filter per band of [curve], in band order. */
    fun cascade(curve: EqCurve, sampleRate: Double): List<Biquad> =
        curve.gainsDb.mapIndexed { band, gain -> design(EqBands.centresHz[band], gain, sampleRate) }
}
