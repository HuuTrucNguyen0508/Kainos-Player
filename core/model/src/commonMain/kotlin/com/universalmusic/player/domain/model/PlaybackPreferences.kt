package com.universalmusic.player.domain.model

enum class SourceSelectionMode {
    AUTOMATIC,
    PREFER_LOSSLESS,
    PREFER_HIGHEST_BITRATE,
    PREFER_SPOTIFY,
    PREFER_YOUTUBE_MUSIC,
    FORCE_SPOTIFY,
    FORCE_YOUTUBE_MUSIC,
    ;

    /** The only provider the listener allows, if they chose one. */
    val forcedProvider: ProviderId?
        get() = when (this) {
            FORCE_SPOTIFY -> ProviderId.SPOTIFY
            FORCE_YOUTUBE_MUSIC -> ProviderId.YOUTUBE_MUSIC
            else -> null
        }
}

data class PlaybackPreferences(
    val sourceSelection: SourceSelectionMode = SourceSelectionMode.AUTOMATIC,
    val preferredProvider: ProviderId? = null,
    val gapless: Boolean = true,
    val volumeLevelling: Boolean = true,
    val perTrackEqualizer: Boolean = true,
) {
    companion object {
        val Default = PlaybackPreferences()
    }
}

data class ResolvedPlayback(
    val track: Track,
    val source: PlaybackSource,
    val fallbacks: List<PlaybackSource>,
    val reason: String,
)

data class SourceFallbackEvent(
    val from: ProviderId,
    val to: ProviderId,
    val message: String,
)
