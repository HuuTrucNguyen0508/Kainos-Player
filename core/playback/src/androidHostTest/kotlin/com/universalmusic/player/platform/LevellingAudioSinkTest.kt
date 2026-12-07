package com.universalmusic.player.platform

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.EqualizerLookup
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LevellingAudioSinkTest {
    @Test fun gaplessFormatHandoverKeepsFilterHistoryAndSeekFlushClearsIt() {
        val processor = LevellingAudioProcessor().apply {
            equalizer = EqualizerLookup { EqCurve.Flat.withBand(8, -6.0) }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sink = LevellingRenderersFactory(context, processor).buildAudioSink(context, false, false)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(44_100).setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        val written = mutableListOf<Short>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ ->
            val samples = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
            while (samples.hasRemaining()) written += samples.get()
        }

        fun write(sample: Short, frames: Int, timeUs: Long) {
            val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
            repeat(frames) { input.putShort(sample) }
            input.flip()
            assertTrue(sink.handleBuffer(input, timeUs, 1))
        }

        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            sink.configure(format.buildUpon().setCustomData(ItemLevel(null, "/first.flac")).build(), 0, null)
            write(10_000, 441, 0)
            assertEquals(441, written.size)

            sink.configure(format.buildUpon().setCustomData(ItemLevel(null, "/second.flac")).build(), 0, null)
            written.clear()
            write(0, 16, 10_000)
            assertNotEquals("The first incoming sample includes the outgoing filter history", 0, written.first().toInt())

            write(10_000, 441, 10_363)
            sink.flush()
            written.clear()
            write(0, 16, 0)
            assertEquals(List(16) { 0.toShort() }, written)
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            sink.reset()
        }
    }
}
