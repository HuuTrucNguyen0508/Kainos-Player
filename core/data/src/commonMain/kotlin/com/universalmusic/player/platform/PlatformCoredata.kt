package com.universalmusic.player.platform

import com.universalmusic.player.data.auth.TokenStore
import com.universalmusic.player.data.cache.MetadataArtworkCache
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.data.history.PlayHistoryStore
import com.universalmusic.player.data.library.UserLibraryStore
import com.universalmusic.player.data.playlist.KainosPlaylistStore
import com.universalmusic.player.data.session.ListeningExchangeStore
import com.universalmusic.player.data.session.ListeningStore
import com.universalmusic.player.data.settings.SettingsStore
import com.universalmusic.player.data.local.LocalLibraryScanCache
import io.ktor.client.HttpClient

expect fun createHttpClient(): HttpClient

expect fun createTokenStore(): TokenStore

expect fun createSettingsStore(): SettingsStore

expect fun createUserLibraryStore(): UserLibraryStore

expect fun createKainosPlaylistStore(): KainosPlaylistStore

expect fun createListeningStore(): ListeningStore

expect fun createListeningExchangeStore(): ListeningExchangeStore

expect fun createPlayHistoryStore(): PlayHistoryStore

expect fun createMetadataArtworkCache(): MetadataArtworkCache

expect fun createHeartedAudioCache(): com.universalmusic.player.data.cache.HeartedAudioCache

expect fun createLocalLibraryScanCache(): LocalLibraryScanCache?

/** Loudness measurements in the app database. */
expect fun createLoudnessStore(): com.universalmusic.player.data.loudness.LoudnessStore?

/** Per-track equalizer curves in the app database. */
expect fun createEqStore(): com.universalmusic.player.data.equalizer.EqStore?

/** Answers of the radio's public lookups in the app database. */
expect fun createRadioLookupCache(): com.universalmusic.player.domain.radio.RadioLookupCache

/** Where track analyses of local files are kept; null keeps them for this run only. */
expect fun createFeatureStore(): com.universalmusic.player.data.feature.FeatureStore?

/** The Spotify account's saved Liked Songs and playlists in the app database. */
expect fun createSpotifyLibraryStore(): com.universalmusic.player.data.spotify.SpotifyLibraryStore

/** Home sync copies the user skipped, in the app database. */
expect fun createHomeSyncSkipStore(): com.universalmusic.player.data.sync.HomeSyncSkipStore

expect fun loadAppConfig(): AppConfig

/**
 * Desktop librespot path that can still read Spotify-owned algorithmic playlists
 * (Discover Weekly) after the Nov 2024 Web API restriction. Android returns null for now.
 */
