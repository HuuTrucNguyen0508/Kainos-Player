package com.universalmusic.player.platform

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.universalmusic.player.data.auth.AuthTokens
import com.universalmusic.player.data.auth.TokenStore
import com.universalmusic.player.data.cache.AndroidHeartedAudioCacheDisk
import com.universalmusic.player.data.cache.AndroidMetadataCacheDisk
import com.universalmusic.player.data.cache.DefaultHeartedAudioCache
import com.universalmusic.player.data.cache.DefaultMetadataArtworkCache
import com.universalmusic.player.data.cache.HeartedAudioCache
import com.universalmusic.player.data.cache.MetadataArtworkCache
import com.universalmusic.player.data.cache.readBoundedArtwork
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.data.db.AndroidLegacyJsonSource
import com.universalmusic.player.data.db.DbKainosPlaylistStore
import com.universalmusic.player.data.db.DbListeningExchangeStore
import com.universalmusic.player.data.db.DbListeningStore
import com.universalmusic.player.data.db.DbPlayHistoryStore
import com.universalmusic.player.data.history.PlayHistoryStore
import com.universalmusic.player.data.db.DbLocalLibraryScanCache
import com.universalmusic.player.data.db.DbUserLibraryStore
import com.universalmusic.player.data.db.KainosDatabase
import com.universalmusic.player.data.db.KainosStorage
import com.universalmusic.player.data.db.storageRead
import com.universalmusic.player.data.db.storageWrite
import com.universalmusic.player.data.library.UserLibraryStore
import com.universalmusic.player.data.playlist.KainosPlaylistStore
import com.universalmusic.player.data.session.ListeningExchangeStore
import com.universalmusic.player.data.session.ListeningStore
import com.universalmusic.player.data.local.LocalLibraryScanCache
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.settings.SettingsStore
import com.universalmusic.player.data.settings.decodeAppSettings
import com.universalmusic.player.domain.failure.StorageArea
import com.universalmusic.player.domain.model.ProviderId
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.HttpTimeout
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private val kainosStorage by lazy {
    KainosStorage(
        openDriver = {
            AndroidSqliteDriver(
                KainosDatabase.Schema,
                androidContext,
                "kainos.db",
                callback = object : AndroidSqliteDriver.Callback(KainosDatabase.Schema) {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }
                },
            )
        },
        legacy = AndroidLegacyJsonSource(androidContext),
        clock = ::currentTimeMillis,
    )
}

actual fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 30_000
    }
    install(ContentNegotiation) { json(json) }
}

actual fun createTokenStore(): TokenStore = PrefsStore(androidContext)

actual fun createSettingsStore(): SettingsStore = PrefsSettingsStore(androidContext)

actual fun createUserLibraryStore(): UserLibraryStore = DbUserLibraryStore(kainosStorage)

actual fun createKainosPlaylistStore(): KainosPlaylistStore = DbKainosPlaylistStore(kainosStorage)

actual fun createListeningStore(): ListeningStore = DbListeningStore(kainosStorage)

actual fun createListeningExchangeStore(): ListeningExchangeStore = DbListeningExchangeStore(kainosStorage)

actual fun createPlayHistoryStore(): PlayHistoryStore = DbPlayHistoryStore(kainosStorage)

actual fun createMetadataArtworkCache(): MetadataArtworkCache {
    val disk = AndroidMetadataCacheDisk(androidContext)
    return DefaultMetadataArtworkCache(
        disk = disk,
        downloadArtwork = ::downloadArtworkBytes,
    )
}

actual fun createHeartedAudioCache(): HeartedAudioCache =
    DefaultHeartedAudioCache(AndroidHeartedAudioCacheDisk(androidContext))

private fun downloadArtworkBytes(url: String): ByteArray? = runCatching {
    java.net.URI(url).toURL().openConnection().apply {
        connectTimeout = 10_000
        readTimeout = 15_000
    }.getInputStream().use { readBoundedArtwork(it::read) }
}.getOrNull()

actual fun createLocalLibraryScanCache(): LocalLibraryScanCache? =
    DbLocalLibraryScanCache(kainosStorage)

actual fun createLoudnessStore(): com.universalmusic.player.data.loudness.LoudnessStore? =
    com.universalmusic.player.data.db.DbLoudnessStore(kainosStorage)

actual fun createEqStore(): com.universalmusic.player.data.equalizer.EqStore? =
    com.universalmusic.player.data.db.DbEqStore(kainosStorage)

actual fun createRadioLookupCache(): com.universalmusic.player.domain.radio.RadioLookupCache =
    com.universalmusic.player.data.db.DbRadioLookupCache(kainosStorage)

actual fun createFeatureStore(): com.universalmusic.player.data.feature.FeatureStore? =
    com.universalmusic.player.data.db.DbFeatureStore(kainosStorage)

actual fun createSpotifyLibraryStore(): com.universalmusic.player.data.spotify.SpotifyLibraryStore =
    com.universalmusic.player.data.db.DbSpotifyLibraryStore(kainosStorage)

actual fun createHomeSyncSkipStore(): com.universalmusic.player.data.sync.HomeSyncSkipStore =
    com.universalmusic.player.data.db.DbHomeSyncSkipStore(kainosStorage)

actual fun loadAppConfig(): AppConfig {
    val prefs = androidContext.getSharedPreferences("ump_config", Context.MODE_PRIVATE)
    return AppConfig(
        spotifyClientId = System.getenv("SPOTIFY_CLIENT_ID") ?: prefs.getString("spotifyClientId", null),
        spotifyRedirectUri = System.getenv("SPOTIFY_REDIRECT_URI")
            ?: "http://127.0.0.1:43821/callback",
        youtubeDataApiKey = System.getenv("YOUTUBE_DATA_API_KEY") ?: prefs.getString("youtubeDataApiKey", null),
    )
}

private class PrefsStore(context: Context) : TokenStore {
    private val prefs = context.getSharedPreferences("ump_tokens", Context.MODE_PRIVATE)

    override suspend fun read(provider: ProviderId): AuthTokens? {
        val raw = prefs.getString(provider.name, null) ?: return null
        return json.decodeFromString(raw)
    }

    override suspend fun write(provider: ProviderId, tokens: AuthTokens) {
        prefs.edit().putString(provider.name, json.encodeToString(tokens)).apply()
    }

    override suspend fun clear(provider: ProviderId) {
        prefs.edit().remove(provider.name).apply()
    }
}

private class PrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences("ump_settings", Context.MODE_PRIVATE)

    override suspend fun read(): AppSettings {
        val raw = prefs.getString("settings", null) ?: return AppSettings()
        return storageRead(StorageArea.SETTINGS) { decodeAppSettings(raw) }
    }

    override suspend fun write(settings: AppSettings) {
        storageWrite(StorageArea.SETTINGS) {
            withContext(Dispatchers.IO) {
                check(prefs.edit().putString("settings", json.encodeToString(settings)).commit()) {
                    "Could not persist app settings"
                }
            }
        }
    }
}
