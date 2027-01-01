package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.cache.HEARTED_AUDIO_CACHE_PROVIDER_PREFIX
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.QualityConfidence
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.formatAudioRate
import com.universalmusic.player.domain.playback.AudioOutputFormat
import com.universalmusic.player.domain.playback.GainSource
import com.universalmusic.player.domain.playback.Levelling
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.SleepTimerMode
import com.universalmusic.player.domain.playback.SleepTimerState
import com.universalmusic.player.domain.playback.formatSleepTimerRemaining
import kotlin.math.roundToInt

internal fun knownDurationMs(reportedDurationMs: Long?, trackDurationMs: Long?): Long? =
    reportedDurationMs?.takeIf { it > 0 } ?: trackDurationMs?.takeIf { it > 0 }

internal fun playbackProgress(positionMs: Long, knownDurationMs: Long?): Float =
    if (knownDurationMs != null) {
        (positionMs.toFloat() / knownDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

internal fun displayedPositionMs(scrubFraction: Float?, knownDurationMs: Long?, positionMs: Long): Long =
    scrubFraction?.let { (it * (knownDurationMs ?: 0)).toLong() } ?: positionMs

internal fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val minutes = total / 60
    val seconds = total % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

/**
 * Badge shown under the title. Spotify's Web API does not report source format, so that
 * quality stays [AudioQuality.label] "Unknown" while the details line keeps 16-bit / 44.1 kHz
 * as a typical decode note. Unresolved tracks say quality is checked on play.
 */
internal fun nowPlayingQualityLabel(
    quality: AudioQuality?,
    hasTrack: Boolean,
    hasResolved: Boolean,
): String? = when {
    !hasTrack -> null
    !hasResolved -> "quality checked on play"
    else -> quality?.label ?: "Unknown"
}

internal enum class QualityClass { HiRes, Cd, Lossy }

internal fun qualityClass(quality: AudioQuality?): QualityClass? = when {
    quality == null || quality.confidence == QualityConfidence.UNKNOWN -> null
    quality.tier == QualityTier.HI_RES -> QualityClass.HiRes
    quality.tier == QualityTier.LOSSLESS &&
        ((quality.bitDepth ?: 16) > 16 || (quality.sampleRateHz ?: 44_100) > 48_000) -> QualityClass.HiRes
    quality.tier == QualityTier.LOSSLESS -> QualityClass.Cd
    else -> QualityClass.Lossy
}

internal fun displayedProviderName(resolvedProviderName: String?, track: Track?): String? =
    resolvedProviderName ?: track?.sources?.firstOrNull()?.provider?.displayName

internal fun actualPlaybackSourceLabel(
    providerTrackId: String?,
    provider: ProviderId?,
    spotifyViaYouTubeMatch: Boolean,
): String? = when {
    providerTrackId?.startsWith(HEARTED_AUDIO_CACHE_PROVIDER_PREFIX) == true -> {
        if (spotifyViaYouTubeMatch) {
            "Playing from YouTube match cache"
        } else {
            "Playing from YouTube cache"
        }
    }
    provider == ProviderId.LOCAL -> "Playing from local file"
    provider == ProviderId.SPOTIFY -> "Playing from Spotify stream"
    provider == ProviderId.YOUTUBE_MUSIC -> "Playing from YouTube stream"
    provider != null -> "Playing from ${provider.displayName}"
    else -> null
}

internal data class AudioSignalPath(
    val providerName: String?,
    val qualityLabel: String?,
    val qualityClass: QualityClass?,
    val actualSourceLabel: String?,
    val sourceNotes: List<String>,
    val levelling: String,
    /** The EQ editor also works for restored library files before Play chooses a source. */
    val equalizerLocation: String?,
    val output: String,
)

internal fun audioSignalPath(now: NowPlayingState, availability: TrackAvailabilityInfo?): AudioSignalPath {
    val resolved = now.resolved
    val source = resolved?.source
    val provider = source?.provider
    val spotify = provider == ProviderId.SPOTIFY
    // Spotify's assumed 16-bit / 44.1 kHz is a typical decode, never a measured source.
    val quality = source?.quality?.let {
        if (spotify && it.confidence == QualityConfidence.ASSUMED) it.copy(confidence = QualityConfidence.UNKNOWN) else it
    }
    val actualSource = actualPlaybackSourceLabel(
        source?.providerTrackId, provider, availability?.isSpotifyViaYouTubeMatch == true,
    )
    val notes = buildList {
        when {
            source == null && now.error != null -> add("No source available. Retry playback to check again.")
            source == null && now.buffering -> add("Choosing a source…")
            source == null -> add("Source chosen on Play")
            quality == null -> add("Source format unknown")
            quality.confidence == QualityConfidence.UNKNOWN -> quality.technicalDetail?.let(::add)
            else -> {
                add(quality.label)
                // Bit depth and rate already appear in the label.
                val limits = listOfNotNull(
                    quality.nyquistHz?.let { "Nyquist ${formatAudioRate(it)}" },
                    quality.theoreticalDynamicRangeDb?.let { "~${it.roundToInt()} dB DR (theoretical)" },
                )
                if (limits.isNotEmpty()) add(limits.joinToString(" · "))
            }
        }
        resolved?.reason?.takeIf { it.isNotBlank() }?.let(::add)
        now.fallback?.message?.takeIf { it.isNotBlank() }?.let(::add)
    }.distinct()
    return AudioSignalPath(
        providerName = displayedProviderName(provider?.displayName, now.track),
        qualityLabel = nowPlayingQualityLabel(quality, now.track != null, source != null),
        qualityClass = qualityClass(quality),
        actualSourceLabel = actualSource,
        sourceNotes = notes,
        levelling = when {
            source == null -> "Volume levelling unknown"
            spotify -> "Spotify manages volume. Gain unknown."
            else -> now.levelling?.let(::levellingLine) ?: "Volume levelling unknown"
        },
        equalizerLocation = equalizerLocation(now),
        output = when {
            spotify -> "Spotify Connect does not report the output format"
            source == null -> "Output format unavailable"
            else -> now.outputFormat?.description() ?: "Output format unavailable"
        },
    )
}

private fun AudioOutputFormat.description(): String {
    val details = listOfNotNull(
        format?.takeIf { it.isNotBlank() },
        sampleRateHz?.takeIf { it > 0 }?.let(::formatAudioRate),
        when (channels) {
            1 -> "Mono"
            2 -> "Stereo"
            else -> channels?.takeIf { it > 0 }?.let { "$it channels" }
        },
    )
    return if (details.isEmpty()) "$engine output format unavailable"
    else "$engine output · ${details.joinToString(" · ")}"
}

/** Only what the engine reported doing; Spotify and unknown tracks get no line. */
internal fun levellingLine(levelling: Levelling): String = when (levelling) {
    Levelling.Off -> "Volume levelling is off"
    Levelling.Untagged -> "No ReplayGain tags or loudness analysis yet, so this track plays at its own level"
    is Levelling.Applied -> {
        val tenths = kotlin.math.round(levelling.gainDb * 10).toInt()
        val gain = "${if (tenths > 0) "+" else "-"}${kotlin.math.abs(tenths) / 10}.${kotlin.math.abs(tenths) % 10} dB"
        when (levelling.source) {
            GainSource.TAGS -> if (tenths == 0) "ReplayGain tags read; volume left unchanged"
            else "Volume levelled by $gain from ReplayGain tags"
            GainSource.ANALYSED -> if (tenths == 0) "Loudness analysed; volume left unchanged"
            else "Analysed loudness: volume levelled by $gain"
        }
    }
}

internal fun showSpotifyOutput(
    explicitDevice: Boolean,
    provider: ProviderId?,
    track: Track?,
    spotifyState: ProviderState,
): Boolean = explicitDevice &&
    (provider == ProviderId.SPOTIFY || track?.sourceFor(ProviderId.SPOTIFY) != null) &&
    (spotifyState == ProviderState.AVAILABLE || spotifyState == ProviderState.RATE_LIMITED)

internal fun canCorrectYouTubeMatch(track: Track?, availability: TrackAvailabilityInfo?): Boolean =
    track != null && (
        availability?.isSpotifyViaYouTubeMatch == true ||
            availability?.playbackSource == PlaybackSourceKind.SPOTIFY_VIA_YOUTUBE_CACHE ||
            (
                track.canonicalId.startsWith("spotify:") &&
                    (availability?.status == TrackAvailability.CACHED || availability?.status == TrackAvailability.FAILED)
                )
        )

internal fun visibleAvailability(info: TrackAvailabilityInfo?): TrackAvailabilityInfo? =
    info?.takeIf {
        it.status == TrackAvailability.CACHED ||
            it.status == TrackAvailability.DOWNLOADING ||
            it.status == TrackAvailability.FAILED ||
            it.status == TrackAvailability.UNAVAILABLE
    }

internal fun availabilityLine(info: TrackAvailabilityInfo): String = buildString {
    append(info.label)
    if (info.isSpotifyViaYouTubeMatch) append(" · Spotify identity kept")
}

internal data class RepeatDisplay(
    val one: Boolean,
    val active: Boolean,
    val tooltip: String,
    val contentDescription: String,
)

internal fun repeatDisplay(mode: RepeatMode): RepeatDisplay = RepeatDisplay(
    one = mode == RepeatMode.ONE,
    active = mode != RepeatMode.OFF,
    tooltip = "Repeat: ${mode.name.lowercase()}",
    contentDescription = "Repeat ${mode.name.lowercase()}. Change repeat mode",
)

internal data class ShuffleDisplay(
    val on: Boolean,
    val tooltip: String,
    val contentDescription: String,
)

internal fun shuffleDisplay(on: Boolean): ShuffleDisplay = ShuffleDisplay(
    on = on,
    tooltip = if (on) "Shuffle on" else "Shuffle off",
    contentDescription = if (on) "Turn shuffle off" else "Turn shuffle on",
)

internal fun sleepTimerRemainingLabel(state: SleepTimerState): String? {
    if (!state.active) return null
    val lead = if (state.fading) "Fading out" else "Sleep"
    return when (state.mode) {
        is SleepTimerMode.Duration ->
            state.remainingMs?.let { "$lead · ${formatSleepTimerRemaining(it)}" } ?: "Sleep timer"
        is SleepTimerMode.EndOfTrack -> "$lead · end of track"
        null -> "Sleep timer"
    }
}

internal fun volumeAfterScroll(current: Float, scrollY: Float): Float? {
    if (scrollY == 0f) return null
    val step = (-scrollY * 0.04f).coerceIn(-0.2f, 0.2f)
    return (current + step).coerceIn(0f, 1f)
}

internal fun volumePercentLabel(volume: Float): String = "${(volume * 100).toInt()}%"

internal enum class VolumeIconKind {
    MUTE,
    DOWN,
    UP,
}

internal fun volumeIconKind(volume: Float): VolumeIconKind = when {
    volume <= 0.001f -> VolumeIconKind.MUTE
    volume < 0.5f -> VolumeIconKind.DOWN
    else -> VolumeIconKind.UP
}
