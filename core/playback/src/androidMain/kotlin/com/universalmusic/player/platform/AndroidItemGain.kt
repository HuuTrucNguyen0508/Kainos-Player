package com.universalmusic.player.platform

import android.content.Context
import android.os.Bundle
import android.os.Handler
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.GainSource
import com.universalmusic.player.domain.playback.LoudnessLookup
import com.universalmusic.player.domain.playback.ReplayGain
import com.universalmusic.player.domain.playback.VolumeLevelling

private const val GAIN_DB = "kainos.level.gainDb"
private const val PEAK = "kainos.level.peak"
private const val EQ_KEY = "kainos.eq.location"
private const val EQ_CURVE = "kainos.eq.curve"

/**
 * What the audio sink applies to one item besides its tags: the analysed gain, and for a local
 * file its EQ curve and the location that names it, so an edit can reach the item playing now.
 */
internal data class ItemLevel(val analysedGain: ReplayGain?, val eq: EqCurve?, val eqKey: String?)

/** Local files only: a stream URL never travels in session metadata. */
internal fun isLocalPlaybackUrl(url: String): Boolean =
    url.startsWith("content:") || url.startsWith("file:") || url.startsWith("/")

/** Carries analysed gain and the EQ curve through the MediaController; file tags still win for gain in the sink. */
internal fun MediaItem.withItemLevel(loudness: LoudnessLookup, equalizer: EqualizerLookup, url: String): MediaItem {
    val gain = loudness.loudnessOf(url)?.let { VolumeLevelling.choose(tags = null, it) }
    val local = isLocalPlaybackUrl(url)
    if (gain == null && !local) return this
    val extras = Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
        gain?.let {
            putDouble(GAIN_DB, it.gainDb)
            it.peak?.let { peak -> putDouble(PEAK, peak) }
        }
        if (local) {
            putString(EQ_KEY, url)
            equalizer.equalizerOf(url)?.let { putString(EQ_CURVE, it.encode()) }
        }
    }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

internal fun MediaItem.itemLevel(): ItemLevel? {
    val extras = mediaMetadata.extras ?: return null
    val key = extras.getString(EQ_KEY)
    val gain = analysedGain()
    if (key == null && gain == null) return null
    return ItemLevel(gain, EqCurve.parse(extras.getString(EQ_CURVE)), key)
}

internal fun MediaItem.analysedGain(): ReplayGain? {
    val extras = mediaMetadata.extras ?: return null
    if (!extras.containsKey(GAIN_DB)) return null
    return ReplayGain(extras.getDouble(GAIN_DB), extras.getDouble(PEAK).takeIf { extras.containsKey(PEAK) }, GainSource.ANALYSED)
}

/** Carries each input item's gain and EQ with its decoded output format, through codec lookahead. */
@OptIn(UnstableApi::class)
internal class ItemGainAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : MediaCodecAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink) {
    private var inputLevel: ItemLevel? = null

    override fun onStreamChanged(
        formats: Array<Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        inputLevel = itemOf(mediaPeriodId)?.itemLevel()
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        // The decoder queues this Format with its samples. MediaCodecAudioRenderer copies
        // customData into the sink format only when those samples reach the output.
        formatHolder.format = formatHolder.format?.buildUpon()?.setCustomData(inputLevel)?.build()
        return super.onInputFormatChanged(formatHolder)
    }

    private fun itemOf(id: MediaSource.MediaPeriodId): MediaItem? = runCatching {
        val timeline = timeline
        if (timeline.isEmpty) return@runCatching null
        val period = timeline.getPeriodByUid(id.periodUid, Timeline.Period())
        timeline.getWindow(period.windowIndex, Timeline.Window()).mediaItem
    }.getOrNull()
}
