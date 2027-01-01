package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.EngineState
import com.universalmusic.player.domain.playback.activeOutput
import com.universalmusic.player.domain.playback.EqBands
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.Levelling
import com.universalmusic.player.domain.playback.PeakingEq
import com.universalmusic.player.domain.playback.ReplayGain
import com.universalmusic.player.domain.playback.VolumeLevelling
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.pow

/**
 * What the mpv and Spotify paths of the desktop engine share: the published state and the facts
 * about what is playing. Mutable members are guarded by [lock], which is also the engine's lock
 * for every transport decision.
 */
internal class DesktopTransport {
    val lock = Any()
    private val published = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = published.asStateFlow()
    val current: EngineState get() = published.value

    var activeGeneration: Long = 0L
    var userPaused = false
    var handle: PlaybackHandle? = null
    var quality: AudioQuality? = null
    var sampleRateHz: Int? = null
    /** Gain the level filter applies to [handle]'s file, from tags or analysis; null when it has neither, and for streams. */
    var replayGain: ReplayGain? = null
    var levellingEnabled = false
    /** [handle]'s EQ curve as it was when its filter was last built; null when it has none, and for streams. */
    var eq: EqCurve? = null
    var equalizerEnabled = false

    /** The level filter [handle]'s file plays through now. */
    fun levelFilterLocked(): String = levellingFilter(levellingEnabled, replayGain, eq.takeIf { equalizerEnabled }, sampleRateHz)

    /** What levelling does to [handle] now. Only local files get mpv's levelling filter. */
    fun levellingLocked(): Levelling? {
        val url = (handle as? PlaybackHandle.Url)?.url ?: return null
        return when {
            !levellingEnabled -> Levelling.Off
            !isLocalMediaUrl(url) -> Levelling.Untagged
            else -> replayGain?.let { Levelling.Applied(VolumeLevelling.appliedGainDb(it), it.source) } ?: Levelling.Untagged
        }
    }

    /** Identifies the newest start request; a start holding an older value must abandon itself. */
    var requestToken = 0L
        private set

    fun publish(state: EngineState) {
        published.value = state.copy(playGeneration = activeGeneration, outputFormat = state.activeOutput)
    }

    fun invalidatePendingStartLocked() {
        requestToken++
    }

    fun spotifyIsActive(): Boolean = synchronized(lock) {
        (handle as? PlaybackHandle.ProviderPlayback)?.provider == ProviderId.SPOTIFY
    }
}

/**
 * mpv's level filter for one file: its gain times its EQ preamp as an explicit volume, then one
 * one-octave `equalizer` per band (double precision, so a 0 dB band is bit-transparent) below the sample rate's cutoff. Off, flat and curved are the same graph with other
 * numbers (unity volume, 0 dB bands): every shape outputs float, so a toggle or an edit replaces
 * the filter in place. A different graph changes the output format, and mpv reopens the output
 * and drops its buffer. A gapless successor carries its own copy as a per-file `af-add`, which
 * replaces this labelled filter from the successor's first sample and leaves other filters alone.
 */
internal fun levellingFilter(enabled: Boolean, gain: ReplayGain?, eq: EqCurve?, sampleRateHz: Int?): String {
    val gainDb = gain?.takeIf { enabled }?.let(VolumeLevelling::appliedGainDb) ?: 0.0
    val rate = sampleRateHz?.toDouble()
    val preampDb = if (eq == null || rate == null) 0.0 else PeakingEq.preampDb(eq, rate)
    val factor = 10.0.pow((gainDb + preampDb) / 20)
    val bands = EqBands.centresHz.indices
        .filter { rate != null && PeakingEq.supportsCentre(EqBands.centresHz[it], rate) }
        .joinToString("") { band ->
            String.format(Locale.ROOT, ",equalizer=f=%s:t=o:w=1:g=%.1f:r=f64", EQ_CENTRE_LABELS[band], eq?.gainsDb?.get(band) ?: 0.0)
        }
    return "@kainos-level:lavfi=[volume=${String.format(Locale.ROOT, "%.6f", factor)}$bands]"
}

private val EQ_CENTRE_LABELS = EqBands.centresHz.map { hz -> if (hz % 1.0 == 0.0) hz.toLong().toString() else hz.toString() }

/** Replaces the level filter of the file mpv is decoding now. */
internal fun levellingCommand(filter: String): String = """["af","add",${Json.encodeToString(filter)}]"""
