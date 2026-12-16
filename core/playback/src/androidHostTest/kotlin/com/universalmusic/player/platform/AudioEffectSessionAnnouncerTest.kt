package com.universalmusic.player.platform

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioEffectSessionAnnouncerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sent = mutableListOf<Intent>()
    private val announcer = AudioEffectSessionAnnouncer(context) { sent += it }

    private fun Intent.summary() = Triple(
        action,
        getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1),
        getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME),
    )

    private val open = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION
    private val close = AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION

    @Test fun openNamesTheSessionThisAppAndMusic() {
        announcer.open(1729)

        assertEquals(listOf(Triple(open, 1729, context.packageName)), sent.map { it.summary() })
        assertEquals(
            AudioEffect.CONTENT_TYPE_MUSIC,
            sent.single().getIntExtra(AudioEffect.EXTRA_CONTENT_TYPE, -1),
        )
    }

    @Test fun eachPlayStartAnnouncesAgainSoARestartedEqualizerFindsTheSession() {
        announcer.open(1729)
        announcer.open(1729)

        assertEquals(listOf(open, open), sent.map { it.action })
    }

    @Test fun aNewSessionClosesTheOldOneFirst() {
        announcer.open(1297)
        announcer.open(1729)

        assertEquals(
            listOf(
                Triple(open, 1297, context.packageName),
                Triple(close, 1297, context.packageName),
                Triple(open, 1729, context.packageName),
            ),
            sent.map { it.summary() },
        )
    }

    @Test fun closeSendsOnceAndOnlyAfterAnOpen() {
        announcer.close()
        announcer.open(1729)
        announcer.close()
        announcer.close()

        assertEquals(listOf(open, close), sent.map { it.action })
        assertEquals(1729, sent.last().getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1))
    }

    @Test fun theGlobalMixIsNeverAnnounced() {
        announcer.open(0)
        announcer.open(1729)
        announcer.open(0)

        assertEquals(listOf(open, close), sent.map { it.action })
    }
}
