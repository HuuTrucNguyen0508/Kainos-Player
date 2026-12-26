package com.universalmusic.player.data.feature

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.loudness.loudnessLocationKey

/**
 * What one full decode of a local file measures, for radio similarity and the waveform seek bar.
 * [bands] is the relative octave spectrum in dB (its mean is 0), one value per EQ band. The top band
 * lies above what the analysis decodes and is 0 for every file.
 */
data class TrackFeatures(
    /** 60 to 200. Whether a song counts as 85 or 170 is a convention, so compare tempos across octaves. */
    val bpm: Double?,
    /** 0..1: how confident the tempo is; similarity ignores a weak one. Trust it from about 0.5. */
    val bpmConfidence: Double,
    /** Mean RMS level in dBFS. */
    val energyDb: Double,
    /** Spread between quiet and loud passages in dB (95th minus 10th percentile of short-term level). */
    val dynamicsDb: Double,
    /** Onsets per second: how busy the track is. */
    val onsetRate: Double,
    val bands: List<Double>,
    val waveform: Waveform,
)

/** Peak level of [BARS] equal slices of the whole track, 0..255 relative to its loudest slice. */
class Waveform private constructor(private val levels: IntArray) {
    val bars: List<Int> get() = levels.asList()

    fun encode(): String = levels.joinToString("") { it.toString(16).padStart(2, '0') }

    override fun equals(other: Any?) = other is Waveform && other.levels.contentEquals(levels)
    override fun hashCode() = levels.contentHashCode()
    override fun toString() = "Waveform(${encode()})"

    companion object {
        const val BARS = 64

        fun of(levels: List<Int>): Waveform {
            require(levels.size == BARS && levels.all { it in 0..255 }) { "A waveform is $BARS levels in 0..255" }
            return Waveform(levels.toIntArray())
        }

        /** Null for text that is not a waveform, such as one from a build with another size. */
        fun parse(text: String?): Waveform? {
            if (text == null || text.length != BARS * 2) return null
            val levels = IntArray(BARS)
            for (i in 0 until BARS) levels[i] = text.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.takeIf { it >= 0 } ?: return null
            return Waveform(levels)
        }
    }
}

private val ISRC = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")

/** The 12 characters of a well-formed ISRC, however a tag spells it ("us-rc1-76-07839"); null for anything else. */
fun isrcOrNull(raw: String?): String? =
    raw?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf(ISRC::matches)

enum class FeatureOrigin { MEASURED, SYNCED }

/**
 * One file's analysis as `track_feature` keeps it, keyed like loudness. A [FeatureOrigin.MEASURED]
 * row with null [features] is a file analysis could not read, which stops a retry until it changes.
 * A [FeatureOrigin.SYNCED] row with null [features] is a file that changed since the peer's values
 * arrived. [isrc] comes from the file's tags; Android cannot read it, so it arrives with the sync.
 */
data class StoredFeatures(
    val location: String,
    val contentLength: Long?,
    val fileModifiedMs: Long?,
    val features: TrackFeatures?,
    val isrc: String?,
    val origin: FeatureOrigin,
    /** [ANALYSIS_VERSION] of the analysis; an older one is measured again. */
    val version: Int = ANALYSIS_VERSION,
) {
    fun measuredFor(subject: LoudnessSubject): Boolean =
        origin == FeatureOrigin.MEASURED && version == ANALYSIS_VERSION &&
            loudnessLocationKey(location) == loudnessLocationKey(subject.location) &&
            contentLength == subject.contentLength && fileModifiedMs == subject.fileModifiedMs

    companion object {
        const val ANALYSIS_VERSION = 1
    }
}

/** A library file as feature sync matches it: [title] tells two versions under one file name apart. */
data class FeatureSubject(val file: LoudnessSubject, val title: String?)

interface FeatureStore {
    suspend fun readAll(): List<StoredFeatures>
    suspend fun upsert(rows: List<StoredFeatures>)
}

/** The analyses this device holds, readable on any thread. */
interface FeatureCatalog {
    fun stored(location: String): StoredFeatures?
    suspend fun record(rows: List<StoredFeatures>)
}
