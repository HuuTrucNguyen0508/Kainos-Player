package com.universalmusic.player.platform

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import android.os.Handler
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.universalmusic.player.domain.playback.Biquad
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.PeakingEq
import com.universalmusic.player.domain.playback.ReplayGain
import com.universalmusic.player.domain.playback.VolumeLevelling
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The gain is a PCM multiply, so a quiet track can be boosted as far as its peak allows: an
 * analysed true peak stops at -1 dBTP, a tagged sample peak at full scale. A tag without a peak
 * gives no such bound, so that track is only ever turned down.
 */
internal fun androidLevellingGainDb(replayGain: ReplayGain): Double =
    VolumeLevelling.appliedGainDb(replayGain, ceilingDb = if (replayGain.peak == null) 0.0 else Double.POSITIVE_INFINITY)

/** What the sink applies to the item at the output: its gain, its EQ curve and the location that names it. */
internal data class StagedLevel(val gain: ReplayGain?, val eq: EqCurve?, val eqKey: String?)

/** An edited curve for the item named [eqKey], applied from the next buffer instead of its staged one. */
internal data class LiveEq(val eqKey: String, val curve: EqCurve?)

/**
 * Applies each item's ReplayGain and EQ curve to its PCM inside Exo's audio sink: its tags, or
 * else the analysed gain [ItemGainAudioRenderer] attached to the decoded format, then a cascade
 * of one-octave peaking filters with the curve's preamp. The sink is configured with every item's
 * format, tags included, before that item's first sample, and it flushes its processors only once
 * the previous item has fully drained into the output. Taking the level at [stage] and switching
 * at that flush puts the change on the boundary sample, where a player volume change set on Exo's
 * item transition lands an output latency late. Filter state resets at every flush. Runs on Exo's
 * playback thread; [enabled], [equalizerEnabled] and [liveEq] are written from Main.
 */
@OptIn(UnstableApi::class)
internal class LevellingAudioProcessor : BaseAudioProcessor() {
    @Volatile var enabled = true
    @Volatile var equalizerEnabled = true
    @Volatile var liveEq: LiveEq? = null
    @Volatile private var staged: StagedLevel? = null
    @Volatile var playing: StagedLevel? = null
        private set

    private var filterCurve: EqCurve? = null
    private var filtersReady = false
    private var eqPreampDb = 0.0
    private var filters: Array<Biquad> = emptyArray()
    /** Transposed direct form II state: two values per filter per channel. */
    private var state = DoubleArray(0)

    fun stage(format: Format) {
        val level = format.customData as? ItemLevel
        staged = StagedLevel(replayGainOf(format.metadata) ?: level?.analysedGain, level?.eq, level?.eqKey)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }

    override fun onFlush() {
        playing = staged
        liveEq?.let { live -> if (live.eqKey != playing?.eqKey) liveEq = null }
        filtersReady = false
        state.fill(0.0)
    }

    override fun onReset() {
        staged = null
        playing = null
        liveEq = null
        filtersReady = false
        state.fill(0.0)
    }

    /** The curve heard now: an edit of the playing item wins over the one it was staged with. */
    private fun currentCurve(): EqCurve? {
        if (!equalizerEnabled) return null
        val level = playing ?: return null
        val live = liveEq
        return if (live != null && live.eqKey == level.eqKey) live.curve else level.eq
    }

    private fun prepareFilters(curve: EqCurve?) {
        if (filtersReady && curve == filterCurve) return
        val channels = inputAudioFormat.channelCount
        val sampleRate = inputAudioFormat.sampleRate.toDouble()
        val next = curve?.let { PeakingEq.cascade(it, sampleRate).filter { f -> f != Biquad.Identity } }.orEmpty()
        eqPreampDb = curve?.let { PeakingEq.preampDb(it, sampleRate) } ?: 0.0
        // A changed curve keeps the running state so an edit does not click; a first build starts clean.
        if (filters.size != next.size || state.size != next.size * channels * 2) state = DoubleArray(next.size * channels * 2)
        filters = next.toTypedArray()
        filterCurve = curve
        filtersReady = true
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val output = replaceOutputBuffer(size)
        val curve = currentCurve()
        prepareFilters(curve)
        val levelDb = (playing?.gain?.takeIf { enabled }?.let(::androidLevellingGainDb) ?: 0.0) + eqPreampDb
        val gain = 10.0.pow(levelDb / 20)
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        when {
            filters.isEmpty() && gain == 1.0 -> output.put(inputBuffer)
            filters.isEmpty() && float -> while (inputBuffer.hasRemaining()) output.putFloat(inputBuffer.float * gain.toFloat())
            filters.isEmpty() -> while (inputBuffer.hasRemaining()) {
                output.putShort((inputBuffer.short * gain).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            else -> {
                val channels = inputAudioFormat.channelCount
                var channel = 0
                while (inputBuffer.hasRemaining()) {
                    val x = if (float) inputBuffer.float.toDouble() else inputBuffer.short / 32768.0
                    val y = filter(x * gain, channel)
                    if (float) output.putFloat(y.toFloat()) else output.putShort((y * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
                    channel = if (channel + 1 == channels) 0 else channel + 1
                }
            }
        }
        output.flip()
    }

    private fun filter(input: Double, channel: Int): Double {
        var x = input
        var index = channel * filters.size * 2
        for (f in filters) {
            val y = f.b0 * x + state[index]
            state[index] = f.b1 * x - f.a1 * y + state[index + 1]
            state[index + 1] = f.b2 * x - f.a2 * y
            x = y
            index += 2
        }
        return x
    }
}

/** Exo's renderers with [levelling] in the audio sink's processing chain. */
@OptIn(UnstableApi::class)
internal class LevellingRenderersFactory(
    context: Context,
    private val levelling: LevellingAudioProcessor,
) : DefaultRenderersFactory(context) {
    /** Swaps Exo's MediaCodec audio renderer for one that stages each item's analysed gain. */
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        val index = out.indexOfFirst { it.javaClass == MediaCodecAudioRenderer::class.java }
        if (index >= 0) {
            out[index] = ItemGainAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, audioSink)
        }
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(levelling))
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                levelling.stage(inputFormat)
                super.configure(inputFormat, specifiedBufferSize, outputChannels)
            }
        }
    }
}
