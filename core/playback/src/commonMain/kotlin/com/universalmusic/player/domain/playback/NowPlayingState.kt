package com.universalmusic.player.domain.playback

import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.model.SourceFallbackEvent
import com.universalmusic.player.domain.model.Track

data class NowPlayingState(
    val track: Track? = null,
    val queueItemId: String? = null,
    val resolved: ResolvedPlayback? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val buffering: Boolean = false,
    val favorite: Boolean = false,
    val fallback: SourceFallbackEvent? = null,
    val error: String? = null,
    /** Set when Spotify playback cannot be confirmed against the receiver. */
    val syncWarning: String? = null,
    /** What volume levelling does to this track; null when it does not apply (Spotify, nothing playing). */
    val levelling: Levelling? = null,
    /** Why the listen before this state ended; null until an entry that was heard has been left. */
    val ended: ListenEnd? = null,
    val outputFormat: AudioOutputFormat? = null,
)

internal val EngineState.activeOutput: AudioOutputFormat?
    get() = when (status) {
        EngineStatus.PLAYING, EngineStatus.PAUSED, EngineStatus.BUFFERING -> outputFormat
        EngineStatus.IDLE, EngineStatus.ENDED, EngineStatus.FAILED -> null
    }
