package com.universalmusic.player.platform

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.media3.common.C

/**
 * Tells system equalizers (Poweramp Equalizer, Wavelet, MusicFX and the like) which audio
 * session ExoPlayer plays on. They attach their effects to the session named in
 * [AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION]; without it they stay on an old,
 * empty session and the equalizer silently does nothing.
 *
 * [open] sends the open broadcast every time it is called, so calling it on each play start
 * lets an equalizer that was killed and restarted find the session again. A different
 * session closes the previous one first. Session 0 is the global output mix and is never
 * announced.
 */
internal class AudioEffectSessionAnnouncer(
    private val context: Context,
    private val send: (Intent) -> Unit = { context.sendBroadcast(it) },
) {
    private var announced = C.AUDIO_SESSION_ID_UNSET

    fun open(sessionId: Int) {
        if (sessionId != announced) close()
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        send(
            intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, sessionId)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC),
        )
        announced = sessionId
    }

    fun close() {
        if (announced == C.AUDIO_SESSION_ID_UNSET) return
        send(intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, announced))
        announced = C.AUDIO_SESSION_ID_UNSET
    }

    private fun intent(action: String, sessionId: Int) = Intent(action)
        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
}
