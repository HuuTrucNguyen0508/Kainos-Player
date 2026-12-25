package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.domain.model.Track
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The local files that sound most like the seed. It knows nothing about songs, only how they
 * measure, which makes it a weak vote beside the services and the whole station for a seed that
 * no service has heard of.
 */
class SoundSource(private val library: suspend () -> RadioLibrary) : OwnMusicSource {
    override val lane = RadioLane.SOUND

    override suspend fun similarTo(seed: Track): List<RadioCandidate> =
        similarTo(seed, OwnMusic(library(), SongIdentities.Shared))

    override fun similarTo(seed: Track, music: OwnMusic, relatedArtists: List<String>): List<RadioCandidate> {
        val sound = music.featuresOf(seed) ?: return emptyList()
        val own = music.copiesOf(seed).mapTo(hashSetOf(seed.canonicalId)) { it.track.canonicalId }
        return music.soundSpace.nearest(sound, own, LIMIT).map { OwnSong(it, music.identity(it)).asCandidate() }
    }

    private companion object {
        const val LIMIT = 60
    }
}

/**
 * Distances between analysed files. Every measure is divided by its spread in this library, so one
 * counted in decibels does not drown one counted in onsets per second.
 */
internal class SoundSpace private constructor(private val points: List<Pair<Track, TrackFeatures>>) {
    private val bandCount = points.maxOfOrNull { it.second.bands.size } ?: 0
    private val bandSpread = DoubleArray(bandCount) { band -> spread { it.bands.getOrNull(band) } }
    private val energySpread = spread { it.energyDb }
    private val dynamicsSpread = spread { it.dynamicsDb }
    private val onsetSpread = spread { it.onsetRate }
    private val tempoSpread = spread { features -> octaves(features.bpm)?.takeIf { features.bpmConfidence > 0 } }

    fun nearest(sound: TrackFeatures, except: Set<String>, limit: Int): List<Track> = points
        .filter { it.first.canonicalId !in except }
        .map { it.first to distance(sound, it.second) }
        .filter { it.second.isFinite() }
        .sortedBy { it.second }
        .take(limit)
        .map { it.first }

    /** 0 for equal sounds; two files picked at random are about 1.4 apart. */
    fun distance(a: TrackFeatures, b: TrackFeatures): Double {
        var sum = 0.0
        var weights = 0.0
        fun add(weight: Double, gap: Double, spread: Double) {
            val scaled = gap / spread
            sum += weight * scaled * scaled
            weights += weight
        }
        val bands = minOf(a.bands.size, b.bands.size, bandCount)
        for (band in 0 until bands) add(BANDS / bands, a.bands[band] - b.bands[band], bandSpread[band])
        add(ENERGY, a.energyDb - b.energyDb, energySpread)
        add(DYNAMICS, a.dynamicsDb - b.dynamicsDb, dynamicsSpread)
        add(ONSETS, a.onsetRate - b.onsetRate, onsetSpread)
        val tempoA = octaves(a.bpm)
        val tempoB = octaves(b.bpm)
        if (tempoA != null && tempoB != null) {
            val confidence = a.bpmConfidence.coerceIn(0.0, 1.0) * b.bpmConfidence.coerceIn(0.0, 1.0)
            if (confidence > 0) add(TEMPO * confidence, tempoGap(tempoA, tempoB), tempoSpread)
        }
        return sqrt(sum / weights)
    }

    private fun spread(measure: (TrackFeatures) -> Double?): Double {
        val values = points.mapNotNull { measure(it.second)?.takeIf(Double::isFinite) }
        if (values.size < 2) return 1.0
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size).takeIf { it > 1e-6 } ?: 1.0
    }

    companion object {
        private const val BANDS = 1.0
        private const val TEMPO = 0.8
        private const val ONSETS = 0.6
        private const val ENERGY = 0.5
        private const val DYNAMICS = 0.4

        /** Beat trackers often land on half or double the tempo, so those count as nearly equal. */
        private const val OCTAVE_PENALTY = 0.05

        fun of(library: RadioLibrary) = SoundSpace(
            library.local.mapNotNull { track -> library.features(track)?.let { track to it } },
        )

        private fun octaves(bpm: Double?): Double? = bpm?.takeIf { it > 0 && it.isFinite() }?.let { ln(it) / ln(2.0) }

        private fun tempoGap(a: Double, b: Double): Double {
            val gap = abs(a - b)
            return minOf(gap, abs(gap - 1) + OCTAVE_PENALTY)
        }
    }
}
