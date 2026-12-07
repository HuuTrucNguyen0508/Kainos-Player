package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.LoudnessLookup
import com.universalmusic.player.domain.playback.PlaybackEngine
import com.universalmusic.player.domain.playback.PlayerSession
import kotlinx.coroutines.CoroutineScope

/** [loudness] supplies analysed gains for local files without ReplayGain tags; [equalizer] each local file's EQ curve. */
expect fun createPlaybackEngine(
    spotify: SpotifyPlaybackController,
    loudness: LoudnessLookup = LoudnessLookup.None,
    equalizer: EqualizerLookup = EqualizerLookup.None,
): PlaybackEngine

/** False when the audio player the engine depends on is missing from this machine. */
expect fun audioPlayerInstalled(): Boolean

expect fun bindPlatformMediaControls(
    session: PlayerSession,
    scope: CoroutineScope,
    toggleFavorite: (Track) -> Boolean,
)

expect fun unbindPlatformMediaControls()
