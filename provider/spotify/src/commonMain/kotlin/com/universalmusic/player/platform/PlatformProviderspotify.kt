package com.universalmusic.player.platform

import com.universalmusic.player.data.spotify.SnapshotFile
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.Track

expect suspend fun fetchLibrespotDiscoverWeekly(playlistId: String? = null): Playlist?

/**
 * Spotify's radio for a track through librespot (seed_to_playlist), minus [excludeCanonicalIds].
 * Throws with the reason (no credentials, helper missing, no radio) instead of returning nothing.
 *
 * Track metadata is one request per track, so [limit] caps how many are read. Null keeps the
 * platform's own size: a batch of 25 on Android, the whole playlist on desktop.
 */
expect suspend fun fetchLibrespotTrackRadio(
    trackId: String,
    excludeCanonicalIds: Set<String>,
    limit: Int? = null,
): List<Track>

expect fun requiresExplicitSpotifyDevice(): Boolean

/** Where the last good Discover Weekly is kept: the metadata cache directory. */
expect fun discoverWeeklySnapshotFile(): SnapshotFile?

/** Best-effort: open Spotify on this device so it can register with Connect. */

expect suspend fun ensureSpotifyConnectClientAvailable(): Boolean

expect fun listenForOAuthRedirect(port: Int, path: String = "/callback"): String

/** Opens authorization after a desktop callback listener is ready. Android returns null and uses its app link. */

expect suspend fun authenticateSpotify(authorizationUrl: String, redirectUri: String): String?

expect fun usesLocalOAuthListener(): Boolean

/** Absolute path of the platform default music folder, or blank when not applicable. */
