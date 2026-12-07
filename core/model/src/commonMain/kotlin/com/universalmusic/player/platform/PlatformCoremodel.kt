package com.universalmusic.player.platform

import com.universalmusic.player.domain.playback.SpotifyObservedPlayback
import kotlinx.coroutines.flow.Flow

expect fun currentTimeMillis(): Long

/** This device's offset from UTC at [epochMs], daylight saving included. */
expect fun localUtcOffsetMs(epochMs: Long): Long

/** The listener's calendar day at [epochMs], counted in days since 1970-01-01. */
fun localEpochDay(epochMs: Long): Long = (epochMs + localUtcOffsetMs(epochMs)).floorDiv(86_400_000L)

/** Best-effort network reachability for download queue / availability labels. */

expect fun isNetworkAvailable(): Boolean

/** True when the active network may cost money (mobile data, a metered hotspot). Desktop: never. */
expect fun isNetworkMetered(): Boolean

/**
 * Monotonic elapsed time in milliseconds while the process is alive.
 * Prefer this over wall-clock for timers (sleep timer) so NTP/clock skew cannot fire early.
 * Resets across process death; timers that rely on it intentionally cancel on reboot.
 */

expect fun monotonicElapsedRealtimeMs(): Long

expect fun sha256Bytes(bytes: ByteArray): ByteArray

expect fun secureRandomBytes(size: Int): ByteArray

expect fun encodeUrl(value: String): String

data class SpotifyPlaybackController(
    val play: suspend (trackId: String) -> Unit,
    val pause: suspend () -> Unit,
    val resume: suspend () -> Unit,
    val seekTo: suspend (positionMs: Long) -> Unit,
    /** Bounded Connect state read. Null when the platform cannot observe the receiver. */
    val observe: (suspend () -> SpotifyObservedPlayback?)? = null,
    val receiverEvents: SpotifyReceiverEvents? = null,
    val setVolume: suspend (Float) -> Unit = {},
    val resumeAt: suspend (positionMs: Long) -> Unit = { resume() },
    /** See [com.universalmusic.player.domain.playback.PlaybackEngine.queueNextSpotify]. */
    val queueNext: (trackId: String?) -> Unit = {},
    /**
     * The pause Kainos itself sends when a track ends or before the next one starts. Unlike [pause]
     * (the listener, audio focus, a stop), the receiver may hold it briefly while it already plays
     * the queued next track.
     */
    val pauseForTransition: suspend () -> Unit = pause,
)

/** Events from the receiver owned by this app, rather than Spotify's delayed Connect snapshot. */
interface SpotifyReceiverEvents {
    val events: Flow<SpotifyReceiverEvent>
    val isAvailable: Boolean
}

data class SpotifyReceiverEvent(
    val kind: Kind,
    val trackId: String,
    val positionMs: Long? = null,
) {
    enum class Kind { PLAYING, BUFFERING, PAUSED, SEEKED, POSITION_CORRECTION, END_OF_TRACK, STOPPED, UNAVAILABLE }
}

expect fun openUrl(url: String)

expect fun platformLabel(): String

/** "<versionName> (<versionCode>)", or "dev" when run outside a packaged build. */
expect fun appVersionLabel(): String
