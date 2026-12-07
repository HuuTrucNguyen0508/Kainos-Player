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
import com.universalmusic.player.data.equalizer.eqLocationKey
import com.universalmusic.player.domain.playback.Biquad
import com.universalmusic.player.domain.playback.EqBands
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.EqualizerLookup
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

/**
 * Applies each item's ReplayGain and EQ curve to its PCM inside Exo's audio sink: its tags, or
 * else the analysed gain [ItemGainAudioRenderer] attached to the decoded format, then a cascade
 * of one-octave peaking filters with the curve's preamp. The sink is configured with every item's
 * format, tags included, before that item's first sample, and it flushes its processors only once
 * the previous item has fully drained into the output. Taking the level at [stage] and switching
 * at that flush puts the change on the boundary sample, where a player volume change set on Exo's
 * item transition lands an output latency late. Runs on Exo's playback thread; Main sets
 * [enabled], [equalizerEnabled] and [equalizer]. Each buffer reads the current curve for its file
 * so updates also reach successors that have already been staged.
 */
@OptIn(UnstableApi::class)
internal class LevellingAudioProcessor : BaseAudioProcessor() {
    @Volatile var enabled = true
    @Volatile var equalizerEnabled = true
    @Volatile var equalizer = EqualizerLookup.None
    private data class StagedLevel(val gain: ReplayGain?, val eqKey: String?)
    private var staged: StagedLevel? = null
    private var playing: StagedLevel? = null

    private var filterCurve: EqCurve? = null
    private var filterFormat: AudioProcessor.AudioFormat? = null
    private var hasActiveFilters = false
    private var eqPreampDb = 0.0
    private var filters: Array<Biquad> = emptyArray()
    /** Transposed direct form II state: two values per filter per channel. */
    private var state = DoubleArray(0)

    fun stage(format: Format) {
        val level = format.customData as? ItemLevel
        staged = StagedLevel(replayGainOf(format.metadata) ?: level?.analysedGain, level?.eqKey?.let(::eqLocationKey))
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }

    override fun onFlush() {
        playing = staged
    }

    fun resetFilterState() = state.fill(0.0)

    override fun onReset() {
        staged = null
        playing = null
        filterFormat = null
        resetFilterState()
    }

    private fun prepareFilters(curve: EqCurve?) {
        val formatChanged = filterFormat != inputAudioFormat
        if (!formatChanged && curve == filterCurve) return
        val sampleRate = inputAudioFormat.sampleRate.toDouble()
        val gains = (curve ?: EqCurve.Flat).gainsDb
        // A 0 dB band keeps its slot. Changing its gain must not move any other band's history.
        filters = EqBands.centresHz.mapIndexedNotNull { band, hz ->
            PeakingEq.design(hz, gains[band], sampleRate).takeIf { PeakingEq.supportsCentre(hz, sampleRate) }
        }.toTypedArray()
        if (formatChanged) state = DoubleArray(filters.size * inputAudioFormat.channelCount * 2)
        hasActiveFilters = filters.any { it != Biquad.Identity }
        eqPreampDb = curve?.let { PeakingEq.preampDb(it, sampleRate) } ?: 0.0
        filterCurve = curve
        filterFormat = inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val output = replaceOutputBuffer(size)
        val curve = playing?.eqKey?.takeIf { equalizerEnabled }?.let(equalizer::equalizerOf)
        prepareFilters(curve)
        val levelDb = (playing?.gain?.takeIf { enabled }?.let(::androidLevellingGainDb) ?: 0.0) + eqPreampDb
        val gain = 10.0.pow(levelDb / 20)
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val filterPcm = hasActiveFilters || state.any { it != 0.0 }
        when {
            !filterPcm && gain == 1.0 -> output.put(inputBuffer)
            !filterPcm && float -> while (inputBuffer.hasRemaining()) output.putFloat(inputBuffer.float * gain.toFloat())
            !filterPcm -> while (inputBuffer.hasRemaining()) {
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

    public override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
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

            override fun flush() {
                // A renderer seek or skip calls this. The sink's format handover flushes its own pipeline.
                levelling.resetFilterState()
                super.flush()
            }
        }
    }
}
