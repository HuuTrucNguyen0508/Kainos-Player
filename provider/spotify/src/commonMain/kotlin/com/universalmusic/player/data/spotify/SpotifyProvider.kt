package com.universalmusic.player.data.spotify

import com.universalmusic.player.data.auth.AuthTokens
import com.universalmusic.player.data.auth.TokenStore
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.domain.model.Album
import com.universalmusic.player.domain.model.Artist
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.PlaylistTracksPage
import com.universalmusic.player.domain.model.ProviderCapabilities
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.SearchResult
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.ProviderRateLimitedException
import com.universalmusic.player.domain.playback.ProviderUnavailableException
import com.universalmusic.player.domain.playback.SpotifyObservedPlayback
import com.universalmusic.player.domain.provider.AuthSession
import com.universalmusic.player.domain.provider.AuthenticatingProvider
import com.universalmusic.player.platform.SpotifyWebPlaybackHost
import com.universalmusic.player.platform.SpotifyWebPlaybackFailure
import com.universalmusic.player.platform.SpotifyWebPlaybackState
import com.universalmusic.player.platform.UnavailableSpotifyWebPlaybackHost
import com.universalmusic.player.platform.describeLibrespotConnectionFailure
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.encodeUrl
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.ensureSpotifyConnectClientAvailable
import com.universalmusic.player.platform.fetchLibrespotTrackRadio
import com.universalmusic.player.platform.secureRandomBytes
import com.universalmusic.player.platform.sha256Bytes
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private const val AUTH_URL = "https://accounts.spotify.com/authorize"
private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
private const val API = "https://api.spotify.com/v1"
private const val PLAYLIST_PAGE_SIZE = 50
private const val LIKED_PAGE_SIZE = 50
private const val CONNECT_PLAYBACK_TIMEOUT_MS = 20_000L
private const val OBSERVE_RATE_LIMIT_DEFAULT_MS = 30_000L
/** A start waits out a 429 at most this long once; a longer Retry-After pauses playback instead. */
internal const val START_RATE_LIMIT_MAX_WAIT_MS = 5_000L
private val SCOPES = listOf(
    "user-read-email",
    "user-read-private",
    "user-library-read",
    "playlist-read-private",
    "playlist-read-collaborative",
    "user-read-playback-state",
    "user-modify-playback-state",
    "user-read-currently-playing",
    "user-read-recently-played",
    "streaming",
)

class SpotifyProvider(
    private val http: HttpClient,
    private val tokens: TokenStore,
    initialConfig: AppConfig,
    private val clock: () -> Long = { currentTimeMillis() },
    private val webPlayback: SpotifyWebPlaybackHost = UnavailableSpotifyWebPlaybackHost,
    private val requireExplicitPlaybackDevice: Boolean = false,
    private val selectedPlaybackDeviceId: () -> String? = { null },
    private val startConnectClient: suspend () -> Boolean = { ensureSpotifyConnectClientAvailable() },
) : AuthenticatingProvider, SpotifyLibraryRemote {
    override val providerId: ProviderId = ProviderId.SPOTIFY

    private val _state = MutableStateFlow(ProviderState.AUTH_REQUIRED)
    override val state: StateFlow<ProviderState> = _state.asStateFlow()

    /**
     * Credential transaction boundary: token read/refresh/persist, login persistence and
     * logout all run under this lock. Lock order is [authMutex] → [mutex], never the reverse.
     */
    private val mutex = Mutex()
    private val authMutex = Mutex()

    /**
     * Bumped (before taking [mutex]) by logout and credential config changes. A refresh or
     * login that finishes under an older generation must not persist or publish its tokens.
     */
    @Volatile
    private var authGeneration: Long = 0

    /** Retry-After deadline from a Connect observer 429; observer calls return null until then. */
    @Volatile
    private var observeCooldownUntilMs: Long = 0

    /** Retry-After deadline from an [optionalCall]'s 429. */
    @Volatile
    private var optionalCooldownUntilMs: Long = 0
    private var config: AppConfig = initialConfig
    private var pendingLogin: PendingLogin? = null
    private var premium: Boolean = false
    private var userId: String? = null
    private var playbackReceiverGeneration = 0L
    private var playbackDeviceId: String? = null
    private var playbackTrackId: String? = null
    private var activePlaybackDeviceId: String?
        get() = playbackDeviceId.takeIf { playbackReceiverGeneration == webPlayback.receiverGeneration }
        set(value) {
            playbackDeviceId = value
            playbackReceiverGeneration = webPlayback.receiverGeneration
        }

    /**
     * The in-app receiver's Connect device id once a track started on it, for its receiver
     * generation. Later starts send play straight to it, skipping the device poll and transfer.
     */
    private var knownReceiverDeviceId: String? = null
    private var knownReceiverGeneration = 0L

    /** Receiver generation whose current track [webPlayback] loaded itself; null when Connect started it. */
    private var directPlaybackGeneration: Long? = null
    private val playingDirectly: Boolean
        get() = directPlaybackGeneration == webPlayback.receiverGeneration

    /** Spotify user id for the signed-in account, when known. */
    fun currentUserId(): String? = userId

    /**
     * Spotify's own radio for [seed] (the "inspired by" mix librespot reads), skipping
     * [excludeCanonicalIds]. Throws with the reason when the radio cannot be read. At most [limit]
     * tracks are read, since each costs a request; null leaves that to the platform.
     */
    suspend fun radio(seed: Track, excludeCanonicalIds: Set<String>, limit: Int? = null): List<Track> {
        val trackId = requireNotNull(seed.sourceFor(ProviderId.SPOTIFY)?.providerTrackId) {
            "${seed.canonicalId} is not a Spotify track"
        }
        return fetchLibrespotTrackRadio(trackId, excludeCanonicalIds, limit)
    }

    suspend fun restore() {
        if (!config.hasSpotifyCredentials) {
            _state.value = ProviderState.NOT_CONFIGURED
            return
        }
        val generation = authGeneration
        try {
            val stored = mutex.withLock {
                if (generation != authGeneration) return
                tokens.read(ProviderId.SPOTIFY)?.let { refreshIfNeeded(it, generation) }
            }
            if (stored == null) {
                if (generation == authGeneration) _state.value = ProviderState.AUTH_REQUIRED
                return
            }
            val status = loadProfileStatus(generation)
            // A logout or config change landed while the profile loaded; its state wins.
            if (generation != authGeneration) return
            when (status) {
                ProfileStatus.Ok -> _state.value = ProviderState.AVAILABLE
                ProfileStatus.QuotaExceeded -> {
                    // Tokens are valid; development-mode account quota is exhausted.
                    premium = true
                    _state.value = ProviderState.RATE_LIMITED
                }
                ProfileStatus.Failed -> {
                    premium = false
                    _state.value = ProviderState.UNAVAILABLE
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            if (generation != authGeneration) return
            premium = false
            _state.value = ProviderState.UNAVAILABLE
        }
    }

    override suspend fun beginLogin(): AuthSession {
        val clientId = config.spotifyClientId?.takeIf { it.isNotBlank() }
            ?: error("Spotify client ID is not configured")
        val verifier = randomUrlSafe(64)
        val state = randomUrlSafe(32)
        authMutex.withLock {
            pendingLogin = PendingLogin(verifier, state, clientId, config.spotifyRedirectUri)
        }
        val challenge = pkceChallenge(verifier)
        val url = buildString {
            append(AUTH_URL)
            append("?response_type=code")
            append("&client_id=").append(encode(clientId))
            append("&redirect_uri=").append(encode(config.spotifyRedirectUri))
            append("&scope=").append(encode(SCOPES.joinToString(" ")))
            append("&code_challenge_method=S256")
            append("&code_challenge=").append(encode(challenge))
            append("&state=").append(encode(state))
        }
        return AuthSession(url, config.spotifyRedirectUri)
    }

    override suspend fun completeLogin(redirectUri: String) {
        authMutex.withLock {
            val generation = authGeneration
            val pending = pendingLogin ?: error("No Spotify login is in progress")
            require(matchesRedirect(redirectUri, pending.redirectUri)) {
                "Spotify returned an unexpected redirect URI"
            }
            val returnedState = queryParam(redirectUri, "state")
            require(returnedState == pending.state) { "Spotify login state did not match" }
            queryParam(redirectUri, "error")?.let { error ->
                pendingLogin = null
                error("Spotify login failed: $error")
            }
            val code = queryParam(redirectUri, "code")
                ?: error("Spotify login did not return an authorization code")
            val tokenResponse = http.submitForm(
                url = TOKEN_URL,
                formParameters = Parameters.build {
                    append("grant_type", "authorization_code")
                    append("code", code)
                    append("redirect_uri", pending.redirectUri)
                    append("client_id", pending.clientId)
                    append("code_verifier", pending.verifier)
                },
            )
            val response = tokenResponse.successBody<SpotifyTokenResponse>("Spotify token exchange")
            mutex.withLock { persist(response, generation = generation) }
            pendingLogin = null
            val status = loadProfileStatus(generation)
            check(generation == authGeneration) { "Spotify session changed during login" }
            when (status) {
                ProfileStatus.Ok -> _state.value = ProviderState.AVAILABLE
                ProfileStatus.QuotaExceeded -> {
                    premium = true
                    _state.value = ProviderState.RATE_LIMITED
                }
                ProfileStatus.Failed -> {
                    // Keep tokens; player endpoints can still work once quota recovers.
                    premium = true
                    _state.value = ProviderState.AVAILABLE
                }
            }
        }
    }

    override suspend fun logout() {
        // Bump first so an in-flight refresh/login holding [mutex] drops its tokens.
        authGeneration++
        mutex.withLock {
            authGeneration++
            tokens.clear(ProviderId.SPOTIFY)
        }
        authMutex.withLock { pendingLogin = null }
        observeCooldownUntilMs = 0
        optionalCooldownUntilMs = 0
        knownReceiverDeviceId = null
        premium = false
        userId = null
        activePlaybackDeviceId = null
        playbackTrackId = null
        directPlaybackGeneration = null
        _state.value = if (config.hasSpotifyCredentials) ProviderState.AUTH_REQUIRED else ProviderState.NOT_CONFIGURED
    }

    override suspend fun isAuthenticated(): Boolean = tokens.read(ProviderId.SPOTIFY) != null && _state.value == ProviderState.AVAILABLE

    override suspend fun search(query: String): SearchResult {
        if (query.isBlank()) return SearchResult()
        val response = optionalCall("Spotify search") { operation ->
            val token = accessToken()
            http.get("$API/search") {
                bearerAuth(token)
                parameter("q", query)
                parameter("type", "track,album,artist,playlist")
                parameter("limit", 10)
            }.successBody<SpotifySearchResponse>(operation)
        }
        return SearchResult(
            tracks = response.tracks?.items?.mapNotNull { it.toDomainOrNull(premium) }.orEmpty(),
            albums = response.albums?.items?.map { it.toDomain(premium) }.orEmpty(),
            artists = response.artists?.items?.map { it.toDomain() }.orEmpty(),
            playlists = response.playlists?.items?.mapNotNull { it?.toDomainOrNull(premium) }.orEmpty(),
        )
    }

    /**
     * Discover Weekly is often omitted from `/me/playlists`. Fall back to search and prefer
     * Spotify-owned (or mixtape-described) matches so Home can still surface it.
     */
    suspend fun searchDiscoverWeekly(): Playlist? {
        val response = optionalCall("Spotify Discover Weekly search") { operation ->
            val token = accessToken()
            http.get("$API/search") {
                bearerAuth(token)
                parameter("q", "Discover Weekly")
                parameter("type", "playlist")
                parameter("limit", 20)
            }.successBody<SpotifySearchResponse>(operation)
        }
        val candidates = response.playlists?.items
            ?.mapNotNull { it?.toDomainOrNull(premium) }
            ?.filter { it.isDiscoverWeekly() }
            .orEmpty()
        return candidates.firstOrNull { it.ownerName.equals("Spotify", ignoreCase = true) }
            ?: candidates.firstOrNull {
                it.description?.contains("weekly mixtape", ignoreCase = true) == true
            }
            ?: candidates.firstOrNull()
    }

    /** Null when Spotify has no such track (any more). */
    override suspend fun getTrack(id: String): Track? = optionalCall("Spotify track lookup") { operation ->
        val token = accessToken()
        val response = http.get("$API/tracks/$id") { bearerAuth(token) }
        if (response.status == HttpStatusCode.NotFound) return@optionalCall null
        response.successBody<SpotifyTrack>(operation).toDomainOrNull(premium)
    }

    /**
     * A Web API call that playback does not wait for. While Spotify asks for a pause, whichever call
     * it told, these fail without being sent: each request made then would extend the pause for
     * playback too. Their own 429 holds back only each other, so a search never stops a start.
     */
    private suspend fun <T> optionalCall(operation: String, send: suspend (operation: String) -> T): T {
        val pauseMs = maxOf(observeCooldownUntilMs, optionalCooldownUntilMs) - clock()
        if (pauseMs > 0) {
            val hint = spotifyRetryAfterHint(((pauseMs + 999) / 1_000).toString())
            throw ProviderRateLimitedException("$operation is waiting out Spotify's rate limit.$hint", pauseMs)
        }
        val generation = authGeneration
        return try {
            send(operation)
        } catch (limited: ProviderRateLimitedException) {
            // A limit of the account or Client ID signed out meanwhile says nothing about the next one.
            if (generation == authGeneration) {
                optionalCooldownUntilMs =
                    maxOf(optionalCooldownUntilMs, clock() + (limited.retryAfterMs ?: OBSERVE_RATE_LIMIT_DEFAULT_MS))
            }
            throw limited
        }
    }

    override suspend fun getAlbum(id: String): Album? {
        val token = accessToken()
        return http.get("$API/albums/$id") { bearerAuth(token) }
            .successBody<SpotifyAlbum>("Spotify album lookup")
            .toDomain(premium)
    }

    /**
     * An album with every song in disc and track order. The album's own song list holds the first
     * 50; longer albums page in through `/albums/{id}/tracks`. Album songs come without their album,
     * so each gets it back here for artwork and Go to album.
     */
    suspend fun getAlbumWithTracks(id: String): Album {
        val albumId = id.trim()
        require(albumId.isNotEmpty()) { "Album id is required" }
        val album = http.get("$API/albums/${encode(albumId)}") { bearerAuth(accessToken()) }
            .refusableBody<SpotifyAlbum>("Spotify album")
        val songs = album.tracks?.items.orEmpty().toMutableList()
        var next = album.tracks?.next
        while (next != null && songs.size < (album.tracks?.total ?: 0)) {
            val page = http.get("$API/albums/${encode(albumId)}/tracks") {
                bearerAuth(accessToken())
                parameter("limit", PLAYLIST_PAGE_SIZE)
                parameter("offset", songs.size)
            }.refusableBody<SpotifyPaging<SpotifyTrack>>("Spotify album songs")
            if (page.items.isEmpty()) break
            songs += page.items
            next = page.next
        }
        val bare = album.copy(tracks = null)
        return album.toDomain(premium).copy(
            tracks = songs.mapNotNull { it.copy(album = it.album ?: bare).toDomainOrNull(premium) },
        )
    }

    /** The artist's most played songs, as Spotify ranks them for this account's country. */
    suspend fun getArtistTopTracks(id: String): List<Track> =
        http.get("$API/artists/${encode(id.trim())}/top-tracks") {
            bearerAuth(accessToken())
            parameter("market", "from_token")
        }.refusableBody<SpotifyTopTracksResponse>("Spotify artist top songs")
            .tracks.mapNotNull { it.toDomainOrNull(premium) }

    /** The artist's albums and singles, newest first as Spotify lists them; songs are not included. */
    suspend fun getArtistAlbums(id: String): List<Album> =
        http.get("$API/artists/${encode(id.trim())}/albums") {
            bearerAuth(accessToken())
            parameter("include_groups", "album,single")
            parameter("limit", 50)
        }.refusableBody<SpotifyPaging<SpotifyAlbum>>("Spotify artist albums")
            .items.map { it.toDomain(premium) }
            .distinctBy { it.canonicalId }

    override suspend fun getArtist(id: String): Artist? {
        val token = accessToken()
        return http.get("$API/artists/$id") { bearerAuth(token) }
            .successBody<SpotifyArtist>("Spotify artist lookup")
            .toDomain()
    }

    override suspend fun getPlaylist(id: String): Playlist? {
        val token = accessToken()
        val playlist = http.get("$API/playlists/$id") { bearerAuth(token) }
            .successBody<SpotifyPlaylist>("Spotify playlist lookup")
            .toDomain(premium)
        val tracks = getPlaylistTracks(id)
        return playlist.copy(tracks = tracks, trackCount = tracks.size)
    }

    /**
     * Pages every track in a playlist (Discover Weekly and user playlists).
     *
     * Uses `/playlists/{id}/items` because `/tracks` returns 403 for the configured
     * developer Client ID. Liked songs stay on `/me/tracks`.
     */
    suspend fun getPlaylistTracks(playlistId: String): List<Track> {
        if (playlistId.isBlank()) return emptyList()
        val result = mutableListOf<Track>()
        var cursor: String? = null
        do {
            val page = getPlaylistTracksPage(playlistId, cursor)
            result += page.tracks
            cursor = page.next
        } while (cursor != null)
        return result
    }

    /**
     * One page of up to 50 entries from `/playlists/{id}/items`, starting at the offset in [cursor]
     * (null for the first page). Entries Spotify cannot show (removed or local files) are skipped,
     * so a page may hold fewer tracks than it covered.
     */
    suspend fun getPlaylistTracksPage(playlistId: String, cursor: String?): PlaylistTracksPage {
        val id = playlistId.trim()
        require(id.isNotEmpty()) { "Playlist id is required" }
        val offset = cursor?.toIntOrNull() ?: 0
        val response = http.get("$API/playlists/$id/items") {
            bearerAuth(accessToken())
            parameter("limit", PLAYLIST_PAGE_SIZE)
            parameter("offset", offset)
            parameter("additional_types", "track")
        }.successBody<SpotifyPaging<SpotifyPlaylistTrack>>("Spotify playlist items")
        val more = response.next != null && response.items.isNotEmpty()
        return PlaylistTracksPage(
            tracks = response.items.mapNotNull { it.resolvedTrack()?.toDomainOrNull(premium) },
            next = if (more) (offset + response.items.size).toString() else null,
            total = response.total,
        )
    }

    override suspend fun getStream(track: Track): PlaybackSource? {
        val source = track.sourceFor(ProviderId.SPOTIFY) ?: return null
        return if (premium) source.copy(isPlayable = true) else source.copy(isPlayable = false)
    }

    override suspend fun getLibraryTracks(): List<Track> {
        val result = mutableListOf<Track>()
        var offset = 0
        do {
            val page = likedSongsPage(offset)
            result += page.entries.mapNotNull { it.track }
            offset += page.entries.size
        } while (page.hasMore)
        return result
    }

    /** Up to 50 Liked Songs from [offset], newest first, including ones Spotify cannot show. */
    override suspend fun likedSongsPage(offset: Int): LikedSongsPage {
        val response = http.get("$API/me/tracks") {
            bearerAuth(accessToken())
            parameter("limit", LIKED_PAGE_SIZE)
            parameter("offset", offset)
        }.successBody<SpotifyPaging<SpotifySavedTrack>>("Spotify saved tracks")
        return LikedSongsPage(
            entries = response.items.map { saved ->
                val track = saved.track
                LikedSongsEntry(
                    spotifyTrackId = track?.id?.takeIf { it.isNotBlank() },
                    addedAt = saved.added_at,
                    track = track?.toDomainOrNull(premium),
                )
            },
            total = response.total,
            hasMore = response.next != null && response.items.isNotEmpty(),
        )
    }

    override suspend fun getUserPlaylists(): List<Playlist> = libraryPlaylistHeads().map { it.playlist }

    /** Every playlist in the user's library with its snapshot_id, without songs. */
    override suspend fun libraryPlaylistHeads(): List<SpotifyPlaylistHead> {
        val token = accessToken()
        val result = mutableListOf<SpotifyPlaylistHead>()
        var offset = 0
        do {
            val response = http.get("$API/me/playlists") {
                bearerAuth(token)
                parameter("limit", 50)
                parameter("offset", offset)
            }.successBody<SpotifyPaging<SpotifyPlaylist>>("Spotify playlists")
            result += response.items.mapNotNull { playlist ->
                playlist.takeIf { it.id.isNotBlank() && it.name.isNotBlank() }?.toDomainOrNull(premium)
                    ?.let { SpotifyPlaylistHead(it, playlist.snapshot_id) }
            }
            offset += response.items.size
        } while (response.next != null && response.items.isNotEmpty())
        return result
    }

    override suspend fun playlistSongs(playlistId: String): List<Track> = getPlaylistTracks(playlistId)

    override suspend fun getCapabilities(): ProviderCapabilities = ProviderCapabilities(
        search = true,
        metadata = true,
        playlists = true,
        library = true,
        playback = premium,
        backgroundPlayback = premium,
        losslessPlayback = false,
    )

    suspend fun startConnectPlayback(spotifyTrackId: String) {
        val deadlineMs = currentTimeMillis() + CONNECT_PLAYBACK_TIMEOUT_MS
        startConnectPlaybackLocked(spotifyTrackId, deadlineMs)
    }

    private fun ensureWithinConnectDeadline(deadlineMs: Long) {
        // Not a hold: one slow track can spend the budget on a receiver that plays the next one.
        if (currentTimeMillis() > deadlineMs) {
            error(
                "Spotify playback timed out while starting the in-app receiver or Connect transfer. " +
                    "Check Settings → Music sources, then try again.",
            )
        }
    }

    private suspend fun startConnectPlaybackLocked(spotifyTrackId: String, deadlineMs: Long, positionMs: Long = 0) {
        if (!requireExplicitPlaybackDevice && startDirectPlayback(spotifyTrackId, positionMs)) return
        directPlaybackGeneration = null
        val token = accessToken()
        ensureWithinConnectDeadline(deadlineMs)
        if (startOnKnownReceiver(token, spotifyTrackId, positionMs)) return
        val target = resolvePlaybackTarget(token, deadlineMs)
        val targetGeneration = webPlayback.receiverGeneration
        // Finding the target may have refreshed a rejected token; the rest of the start uses the new one.
        val playToken = accessToken()
        // #region agent log
        debugSpotifyLog(
            "H1",
            "SpotifyProvider.startConnectPlayback",
            "playback target resolved",
            mapOf(
                "kainosLocal" to target.kainosLocal,
                "hasActiveDevice" to target.hasActiveDevice,
                "devicePrefix" to target.deviceId.take(8),
            ),
        )
        // #endregion
        if (!target.hasActiveDevice) {
            val transfer = sendStartRequest(playToken) { current ->
                http.put("$API/me/player") {
                    bearerAuth(current)
                    contentType(ContentType.Application.Json)
                    setBody(SpotifyTransferRequest(deviceIds = listOf(target.deviceId), play = false))
                }
            }
            // Transfer can 404 briefly after Spotify launches; play with device_id still retries activation.
            if (!transfer.status.isSuccess() && transfer.status.value != 404) {
                transfer.requireSuccess("Spotify Connect device transfer")
            }
        }
        var lastError: String? = null
        repeat(3) { attempt ->
            val response = sendPlay(playToken, target.deviceId, spotifyTrackId, positionMs)
            if (response.status.isSuccess()) {
                // #region agent log
                debugSpotifyLog(
                    "H1",
                    "SpotifyProvider.startConnectPlayback",
                    "direct play succeeded",
                    mapOf("attempt" to attempt + 1),
                )
                // #endregion
                if (requireExplicitPlaybackDevice) {
                    confirmPlaybackOnTarget(playToken, target, spotifyTrackId)
                }
                playbackTrackId = spotifyTrackId
                activePlaybackDeviceId = target.deviceId
                playbackReceiverGeneration = targetGeneration
                if (target.kainosLocal && targetGeneration == webPlayback.receiverGeneration) {
                    knownReceiverDeviceId = target.deviceId
                    knownReceiverGeneration = targetGeneration
                }
                return
            }
            lastError = runCatching { response.bodyAsText() }.getOrNull()
            // #region agent log
            debugSpotifyLog(
                "H1",
                "SpotifyProvider.startConnectPlayback",
                "direct play failed",
                mapOf("attempt" to attempt + 1, "status" to response.status.value),
            )
            // #endregion
            if (response.status == HttpStatusCode.Forbidden) {
                // The player refused the command itself (no Premium, or a receiver that cannot load it);
                // every next track would be refused the same way.
                val reason = lastError?.let { SPOTIFY_ERROR_MESSAGE.find(it)?.groupValues?.get(1) }
                throw ProviderUnavailableException("Spotify's player refused to start playback (403)${reason?.let { ": $it" }.orEmpty()}.")
            }
            if (response.status.value !in setOf(404, 502, 503)) {
                response.requireSuccess("Spotify Connect playback")
            }
            delay(250L * (attempt + 1))
        }
        error("Spotify Connect playback failed${lastError?.let { ": $it" }.orEmpty()}")
    }

    /**
     * The in-app receiver keeps its Connect device id while it runs, and a track already started on
     * it, so play goes straight there: one Web API call per track instead of a device poll, a
     * transfer and a play. False (after a 404, or with no known receiver) uses the full path.
     */
    private suspend fun startOnKnownReceiver(token: String, spotifyTrackId: String, positionMs: Long): Boolean {
        if (requireExplicitPlaybackDevice) return false
        val deviceId = knownReceiverDeviceId ?: return false
        // A receiver that exited is restarted here; a restarted one has a new generation and must be found again.
        val device = runCatching { webPlayback.ensureDeviceReady() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val generation = webPlayback.receiverGeneration
        if (device == null || generation != knownReceiverGeneration) {
            knownReceiverDeviceId = null
            return false
        }
        val response = sendPlay(token, deviceId, spotifyTrackId, positionMs)
        if (generation != webPlayback.receiverGeneration) {
            knownReceiverDeviceId = null
            return false
        }
        if (response.status == HttpStatusCode.TooManyRequests) response.requireSuccess("Spotify Connect playback")
        if (!response.status.isSuccess()) {
            // 404 once the device is gone; a 5xx while Spotify lost it. The full path finds it again.
            PlaybackTrace.log("Spotify", "known receiver answered ${response.status.value}; finding it again")
            knownReceiverDeviceId = null
            return false
        }
        playbackTrackId = spotifyTrackId
        activePlaybackDeviceId = deviceId
        return true
    }

    private suspend fun sendPlay(token: String, deviceId: String, spotifyTrackId: String, positionMs: Long) =
        sendStartRequest(token) { current ->
            http.put("$API/me/player/play") {
                bearerAuth(current)
                parameter("device_id", deviceId)
                contentType(ContentType.Application.Json)
                setBody(SpotifyPlayRequest(uris = listOf("spotify:track:$spotifyTrackId"), positionMs = positionMs.coerceAtLeast(0)))
            }
        }

    /**
     * One Web API call on the way to starting a track. A 401 refreshes the token once and resends.
     * A 429 waits out a Retry-After of at most [START_RATE_LIMIT_MAX_WAIT_MS] once and resends; a
     * longer one comes back as is, so the caller fails with [ProviderRateLimitedException].
     */
    private suspend fun sendStartRequest(token: String, send: suspend (token: String) -> HttpResponse): HttpResponse {
        val generation = authGeneration
        var current = token
        var response = send(current)
        check(generation == authGeneration) { "Spotify session changed during start" }
        if (response.status == HttpStatusCode.Unauthorized) {
            PlaybackTrace.log("Spotify", "Web API answered 401 while starting; refreshing the token once")
            current = refreshRejectedToken(current)
            response = send(current)
        }
        if (response.status == HttpStatusCode.TooManyRequests) {
            val waitMs = response.retryAfterMsOrNull()
            if (waitMs != null && waitMs <= START_RATE_LIMIT_MAX_WAIT_MS) {
                PlaybackTrace.log("Spotify", "Web API answered 429 while starting; retrying once after $waitMs ms")
                delay(waitMs)
                check(generation == authGeneration) { "Spotify session changed during start" }
                response = send(current)
            }
            check(generation == authGeneration) { "Spotify session changed during start" }
            if (response.status == HttpStatusCode.TooManyRequests) {
                // Observers and volume would hit the same limit; hold them until it lifts.
                val cooldownMs = response.retryAfterMsOrNull() ?: OBSERVE_RATE_LIMIT_DEFAULT_MS
                observeCooldownUntilMs = maxOf(observeCooldownUntilMs, clock() + cooldownMs)
            }
        }
        return response
    }

    /**
     * Every Connect start costs several sequential Web API calls plus Spotify's push back to the
     * receiver, which is slow on mobile data. An in-process receiver can load the track itself.
     */
    private suspend fun startDirectPlayback(spotifyTrackId: String, positionMs: Long): Boolean {
        val generation = webPlayback.receiverGeneration
        // A receiver recovered mid-load is not the one that loaded the track.
        if (!webPlayback.playTrack(spotifyTrackId, positionMs) || generation != webPlayback.receiverGeneration) return false
        playbackTrackId = spotifyTrackId
        activePlaybackDeviceId = null
        directPlaybackGeneration = generation
        return true
    }

    suspend fun getConnectDevices(): List<SpotifyConnectDevice> =
        fetchConnectDevices(accessToken()).mapNotNull(SpotifyDevice::toConnectDeviceOrNull)

    private suspend fun resolvePlaybackTarget(token: String): ConnectPlaybackTarget =
        resolvePlaybackTarget(token, deadlineMs = currentTimeMillis() + CONNECT_PLAYBACK_TIMEOUT_MS)

    private suspend fun resolvePlaybackTarget(token: String, deadlineMs: Long): ConnectPlaybackTarget {
        if (requireExplicitPlaybackDevice) return resolveExplicitPlaybackTarget(token)

        val stored = tokens.read(ProviderId.SPOTIFY)
        val granted = stored?.scopes.orEmpty()
        val hasStreaming = "streaming" in granted
        // #region agent log
        debugSpotifyLog(
            "H4",
            "SpotifyProvider.resolvePlaybackTarget",
            "scope check",
            mapOf("hasStreaming" to hasStreaming, "scopeCount" to granted.size),
        )
        // #endregion

        if (hasStreaming || !webPlayback.requiresStreamingScope) {
            ensureWithinConnectDeadline(deadlineMs)
            val device = runCatching { webPlayback.ensureDeviceReady() }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                // #region agent log
                debugSpotifyLog(
                    "H2",
                    "SpotifyProvider.resolvePlaybackTarget",
                    "web playback ensure failed",
                    mapOf("error" to (failure.message ?: "unknown"), "state" to webPlayback.state.value.toString()),
                )
                // #endregion
                null
            }
            if (device != null) {
                ensureWithinConnectDeadline(deadlineMs)
                val deviceId = device.deviceId ?: device.deviceName?.let { name ->
                    waitForNamedConnectDevice(token, name, deadlineMs)?.id
                }
                if (deviceId.isNullOrBlank()) {
                    webPlaybackFailureMessage()?.let { throw ProviderUnavailableException(it) }
                    throw ProviderUnavailableException(
                        "Kainos Player started the Spotify receiver, but Spotify did not register its Connect device. " +
                            "Set up in-app Spotify playback again in Settings, then retry.",
                    )
                }
                return ConnectPlaybackTarget(
                    deviceId = deviceId,
                    // Receiver startup only registers the device. Activate it before playback.
                    hasActiveDevice = false,
                    kainosLocal = true,
                )
            }
            if (webPlayback.state.value is SpotifyWebPlaybackState.ActivationRequired) {
                error("Spotify needs one-time browser audio activation. Use Enable Audio in the Kainos Player window.")
            }
            webPlaybackFailureMessage()?.let { throw ProviderUnavailableException(it) }
        }

        var devices = listConnectDevices(token)
        if (devices.isEmpty()) {
            startConnectClient()
            for (attempt in 1..12) {
                ensureWithinConnectDeadline(deadlineMs)
                delay(1_000)
                devices = listConnectDevices(token)
                if (devices.isNotEmpty()) break
            }
        }
        if (devices.isEmpty()) {
            val hint = if (!hasStreaming) {
                " Reconnect Spotify in Settings to enable Linux web playback (streaming scope)."
            } else {
                ""
            }
            error(
                "No Spotify Connect device found. Could not start Kainos web playback or detect Spotify." +
                    hint +
                    " Open Spotify on this computer (or another Premium device), then try again.",
            )
        }
        val preferred = devices.firstOrNull { it.isActive }
            ?: devices.firstOrNull { it.type.equals("Computer", ignoreCase = true) }
            ?: devices.first()
        return ConnectPlaybackTarget(
            deviceId = preferred.id!!,
            hasActiveDevice = preferred.isActive,
            kainosLocal = false,
            deviceName = preferred.name,
        )
    }

    private suspend fun resolveExplicitPlaybackTarget(token: String): ConnectPlaybackTarget {
        val selectedId = selectedPlaybackDeviceId()?.trim().orEmpty()
        if (selectedId.isEmpty()) {
            error(
                "Choose a Spotify Connect device in Now Playing → Spotify output before playing. " +
                    "Pick this phone, a computer, a speaker, or any other available device.",
            )
        }

        var devices = fetchConnectDevices(token)
        var selected = devices.firstOrNull { it.id == selectedId }
        if (selected == null) {
            val alternatives = devices.mapNotNull(SpotifyDevice::toConnectDeviceOrNull)
                .filterNot { it.id == selectedId }
            if (alternatives.isNotEmpty()) {
                error(selectedDeviceMissingMessage(selectedId, alternatives))
            }
            // Nothing else is online. Try launching the local Spotify app so this phone can appear.
            startConnectClient()
            for (attempt in 0 until 12) {
                devices = fetchConnectDevices(token)
                selected = devices.firstOrNull { it.id == selectedId }
                if (selected != null) break
                if (attempt < 11) delay(1_000)
            }
        }
        val device = selected
        if (device == null) {
            val alternatives = devices.mapNotNull(SpotifyDevice::toConnectDeviceOrNull)
                .filterNot { it.id == selectedId }
            error(selectedDeviceMissingMessage(selectedId, alternatives))
        }
        if (device.isRestricted) {
            error(
                "${device.displayName()} cannot be controlled through Spotify. " +
                    "Choose another Spotify device in Now Playing → Spotify output.",
            )
        }

        requireSpotifyVolume(device)
        return ConnectPlaybackTarget(
            deviceId = selectedId,
            hasActiveDevice = device.isActive,
            deviceName = device.name,
        )
    }

    private suspend fun confirmPlaybackOnTarget(
        token: String,
        target: ConnectPlaybackTarget,
        spotifyTrackId: String,
    ) {
        repeat(3) { attempt ->
            val response = http.get("$API/me/player") { bearerAuth(token) }
            if (response.status.isSuccess() && response.status != HttpStatusCode.NoContent) {
                val playback = response.body<SpotifyCurrentPlaybackResponse>()
                if (
                    playback.device?.id == target.deviceId &&
                    playback.item?.id == spotifyTrackId &&
                    playback.isPlaying
                ) {
                    requireSpotifyVolume(playback.device)
                    return
                }
            } else if (!response.status.isSuccess()) {
                response.requireSuccess("Spotify playback confirmation")
            }
            if (attempt < 2) delay(250L * (attempt + 1))
        }
        val label = target.deviceName?.takeIf { it.isNotBlank() } ?: "the selected device"
        error(
            "Spotify playback on $label was not confirmed. " +
                "Open Spotify on that device, check its volume and output, then try again. " +
                "Or pick a different Connect device in Now Playing → Spotify output.",
        )
    }

    suspend fun setConnectVolume(volume: Float) {
        try {
            if (webPlayback.setVolume(volume)) return
            if (clock() < observeCooldownUntilMs) return
            val token = accessToken()
            val response = http.put("$API/me/player/volume") {
                bearerAuth(token)
                parameter("volume_percent", (volume.coerceIn(0f, 1f) * 100).toInt())
                activePlaybackDeviceId?.let { parameter("device_id", it) }
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                observeCooldownUntilMs = clock() + response.retryAfterMs(OBSERVE_RATE_LIMIT_DEFAULT_MS)
            }
            if (!response.status.isSuccess()) {
                com.universalmusic.player.platform.PlaybackTrace.log("Spotify", "volume update failed: ${response.status.value}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            com.universalmusic.player.platform.PlaybackTrace.log("Spotify", "volume update failed: ${failure::class.simpleName}")
        }
    }

    private suspend fun listConnectDevices(token: String): List<SpotifyDevice> =
        fetchConnectDevices(token)
            .filter { !it.isRestricted && !it.id.isNullOrBlank() }

    private suspend fun fetchConnectDevices(token: String): List<SpotifyDevice> =
        sendStartRequest(token) { current -> http.get("$API/me/player/devices") { bearerAuth(current) } }
            .successBody<SpotifyDevicesResponse>("Spotify devices")
            .devices

    private suspend fun waitForNamedConnectDevice(
        token: String,
        name: String,
        deadlineMs: Long = currentTimeMillis() + CONNECT_PLAYBACK_TIMEOUT_MS,
    ): SpotifyDevice? {
        repeat(12) { attempt ->
            ensureWithinConnectDeadline(deadlineMs)
            val devices = listConnectDevices(token)
            devices.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
            if (attempt < 11) delay(1_000)
        }
        // Refresh a dead-child failure before returning the registration error.
        ensureWithinConnectDeadline(deadlineMs)
        webPlayback.ensureDeviceReady()
        return null
    }

    private fun webPlaybackFailureMessage(): String? = when (val current = webPlayback.state.value) {
        is SpotifyWebPlaybackState.Failed -> when (val reason = current.reason) {
            SpotifyWebPlaybackFailure.LibrespotNotFound ->
                "librespot is not installed. Run scripts/install-librespot.sh, then try again."
            SpotifyWebPlaybackFailure.LibrespotAuthenticationRequired ->
                "Spotify in-app playback needs a one-time librespot sign-in. Open Settings → Music sources and choose Set up in-app Spotify playback."
            is SpotifyWebPlaybackFailure.LibrespotExited ->
                describeLibrespotConnectionFailure(reason.detail)
                    ?: reason.detail
                    ?: "librespot stopped before its Spotify Connect device was ready."
            is SpotifyWebPlaybackFailure.Message -> reason.detail
            else -> null
        }
        else -> null
    }

    /**
     * One Connect state read for desktop reconciliation. Failures return null so a
     * rate limit or empty player does not fail the local transport.
     */
    suspend fun observeConnectPlayback(): SpotifyObservedPlayback? {
        // Honour a previous 429's Retry-After instead of re-hitting the API every poll.
        if (clock() < observeCooldownUntilMs) return null
        return try {
            val token = accessToken()
            val response = http.get("$API/me/player") { bearerAuth(token) }
            if (response.status == HttpStatusCode.TooManyRequests) {
                observeCooldownUntilMs = clock() + response.retryAfterMs(OBSERVE_RATE_LIMIT_DEFAULT_MS)
                return null
            }
            if (!response.status.isSuccess() || response.status == HttpStatusCode.NoContent) return null
            val playback = response.body<SpotifyCurrentPlaybackResponse>()
            SpotifyObservedPlayback(
                isPlaying = playback.isPlaying,
                progressMs = playback.progressMs,
                trackId = playback.item?.id,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun pauseConnectPlayback() {
        if (playingDirectly && webPlayback.pause()) return
        pauseThroughWebApi()
    }

    suspend fun pauseConnectPlaybackForTransition() {
        if (playingDirectly && webPlayback.pauseForTransition()) return
        pauseThroughWebApi()
    }

    private suspend fun pauseThroughWebApi() {
        val response = http.put("$API/me/player/pause") {
            bearerAuth(accessToken())
            activePlaybackDeviceId?.let { parameter("device_id", it) }
        }
        // No active Connect session (e.g. librespot not running) — treat as already paused.
        if (response.status.value == 404) return
        response.requireSuccess("Spotify Connect pause")
    }

    suspend fun resumeConnectPlayback() = resumeConnectPlayback(0)

    suspend fun resumeConnectPlayback(positionMs: Long) {
        val trackId = playbackTrackId
        fun receiverReplaced() = trackId != null && playbackReceiverGeneration != webPlayback.receiverGeneration
        if (!receiverReplaced() && playingDirectly && webPlayback.resume()) return
        // The token fetch can suspend across a receiver recovery, so check again before choosing the device.
        val token = if (receiverReplaced()) null else accessToken()
        if (token == null || receiverReplaced()) {
            startConnectPlaybackLocked(checkNotNull(trackId), currentTimeMillis() + CONNECT_PLAYBACK_TIMEOUT_MS, positionMs)
            return
        }
        val device = activePlaybackDeviceId
        val response = http.put("$API/me/player/play") {
            bearerAuth(token)
            device?.let { parameter("device_id", it) }
        }
        response.requireSuccess("Spotify Connect resume")
    }

    suspend fun seekConnectPlayback(positionMs: Long) {
        if (playingDirectly && webPlayback.seek(positionMs)) return
        val response = http.put("$API/me/player/seek") {
            bearerAuth(accessToken())
            parameter("position_ms", positionMs.coerceAtLeast(0))
            activePlaybackDeviceId?.let { parameter("device_id", it) }
        }
        response.requireSuccess("Spotify Connect seek")
    }

    /**
     * Applies [next]. A new Client ID or redirect signs out unless [clearSessionOnChange] is false
     * (a launch reading its saved settings keeps the saved session). Returns true when it signed out.
     */
    suspend fun updateConfig(next: AppConfig, clearSessionOnChange: Boolean = true): Boolean {
        val credentialsChanged = config.spotifyClientId != next.spotifyClientId ||
            config.spotifyRedirectUri != next.spotifyRedirectUri
        if (credentialsChanged) {
            // Tokens and rate limits belong to the old Client ID.
            authGeneration++
            observeCooldownUntilMs = 0
            optionalCooldownUntilMs = 0
        }
        val signsOut = credentialsChanged && clearSessionOnChange
        if (signsOut) logout()
        config = next
        restore()
        return signsOut
    }

    private suspend fun accessToken(): String = mutex.withLock {
        val generation = authGeneration
        val stored = tokens.read(ProviderId.SPOTIFY) ?: error("Spotify is not connected")
        refreshIfNeeded(stored, generation).accessToken
    }

    /** Used by the desktop Web Playback host token endpoint. */
    suspend fun validAccessToken(): String = accessToken()

    suspend fun missingStreamingScope(): Boolean {
        val scopes = tokens.read(ProviderId.SPOTIFY)?.scopes.orEmpty()
        return scopes.isNotEmpty() && "streaming" !in scopes
    }

    /**
     * Spotify rejected [rejected] before its expiry (revoked, or a clock off by more than the
     * margin). Refreshes it once, unless another call already replaced it.
     */
    private suspend fun refreshRejectedToken(rejected: String): String = mutex.withLock {
        val generation = authGeneration
        val stored = tokens.read(ProviderId.SPOTIFY) ?: error("Spotify is not connected")
        if (stored.accessToken != rejected) return@withLock refreshIfNeeded(stored, generation).accessToken
        if (stored.refreshToken.isNullOrBlank()) {
            error("Spotify needs to be reconnected. Open Settings and connect Spotify again.")
        }
        refresh(stored, generation).accessToken
    }

    /** Caller must hold [mutex]; [generation] is the [authGeneration] seen when the transaction began. */
    private suspend fun refreshIfNeeded(stored: AuthTokens, generation: Long): AuthTokens {
        if (!stored.isExpired(clock()) || stored.refreshToken.isNullOrBlank()) {
            return stored
        }
        return refresh(stored, generation)
    }

    /** Caller must hold [mutex]. [stored] must carry a refresh token. */
    private suspend fun refresh(stored: AuthTokens, generation: Long): AuthTokens {
        val refreshToken = checkNotNull(stored.refreshToken)
        val clientId = config.spotifyClientId ?: error("Spotify client ID is not configured")
        val tokenResponse = http.submitForm(
            url = TOKEN_URL,
            formParameters = Parameters.build {
                append("grant_type", "refresh_token")
                append("refresh_token", refreshToken)
                append("client_id", clientId)
            },
        )
        if (tokenResponse.status == HttpStatusCode.BadRequest) {
            val body = runCatching { tokenResponse.bodyAsText() }.getOrNull().orEmpty()
            if (body.contains("invalid_grant")) {
                if (generation == authGeneration) {
                    tokens.clear(ProviderId.SPOTIFY)
                    _state.value = ProviderState.AUTH_REQUIRED
                }
                error("Spotify needs to be reconnected. Open Settings and connect Spotify again.")
            }
        }
        val response = tokenResponse.successBody<SpotifyTokenResponse>("Spotify token refresh")
        return persist(response, stored.refreshToken, generation)
    }

    /** Caller must hold [mutex]. Refuses to write tokens for a session that was logged out meanwhile. */
    private suspend fun persist(
        response: SpotifyTokenResponse,
        previousRefresh: String? = null,
        generation: Long,
    ): AuthTokens {
        check(generation == authGeneration) { "Spotify session changed; discarding refreshed tokens" }
        val stored = AuthTokens(
            accessToken = response.accessToken,
            refreshToken = response.refreshToken ?: previousRefresh,
            expiresAtEpochMs = clock() + response.expiresIn * 1000,
            scopes = response.scope?.split(' ').orEmpty(),
        )
        tokens.write(ProviderId.SPOTIFY, stored)
        return stored
    }

    private suspend fun loadProfile() {
        when (loadProfileStatus()) {
            ProfileStatus.Ok -> Unit
            ProfileStatus.QuotaExceeded -> error(SPOTIFY_QUOTA_MESSAGE)
            ProfileStatus.Failed -> error("Spotify profile could not be loaded. Check your connection and try again.")
        }
    }

    private suspend fun loadProfileStatus(generation: Long? = null): ProfileStatus {
        val token = tokens.read(ProviderId.SPOTIFY)?.accessToken ?: return ProfileStatus.Failed
        val response = http.get("$API/me") { bearerAuth(token) }
        if (response.status.value == 429) {
            val body = runCatching { response.bodyAsText() }.getOrNull().orEmpty()
            return if ("QUOTA_EXCEEDED" in body) {
                ProfileStatus.QuotaExceeded
            } else {
                ProfileStatus.QuotaExceeded // treat other 429s the same for profile
            }
        }
        if (!response.status.isSuccess()) {
            return ProfileStatus.Failed
        }
        val me = response.body<SpotifyUser>()
        // Don't resurrect the profile of a session that was logged out meanwhile.
        if (generation != null && generation != authGeneration) return ProfileStatus.Failed
        // Spotify's current profile response no longer guarantees the legacy product field.
        // Player endpoints enforce Premium eligibility, so a valid user session may attempt Connect playback.
        userId = me.id.takeIf { it.isNotBlank() }
        premium = userId != null
        return ProfileStatus.Ok
    }
}

private enum class ProfileStatus { Ok, QuotaExceeded, Failed }

private const val SPOTIFY_QUOTA_MESSAGE =
    "Spotify development quota exceeded for this developer account. " +
        "Wait for the quota window to reset, avoid reloading the full liked library repeatedly, " +
        "or request Extended Quota in the Spotify Developer Dashboard."


@OptIn(ExperimentalEncodingApi::class)
internal fun pkceChallenge(verifier: String): String {
    val hash = sha256Bytes(verifier.encodeToByteArray())
    return Base64.UrlSafe.encode(hash).trimEnd('=')
}

internal fun randomUrlSafe(length: Int): String {
    require(length > 0)
    val bytes = secureRandomBytes((length * 3 + 3) / 4)
    return Base64.UrlSafe.encode(bytes).trimEnd('=').take(length)
}

internal fun encode(value: String): String = encodeUrl(value)

internal fun queryParam(uri: String, key: String): String? {
    return runCatching { Url(uri).parameters[key] }.getOrNull()
}

private fun matchesRedirect(actual: String, expected: String): Boolean = runCatching {
    val actualUrl = Url(actual)
    val expectedUrl = Url(expected)
    actualUrl.protocol.name.equals(expectedUrl.protocol.name, ignoreCase = true) &&
        actualUrl.host.equals(expectedUrl.host, ignoreCase = true) &&
        actualUrl.port == expectedUrl.port &&
        actualUrl.encodedPath == expectedUrl.encodedPath
}.getOrDefault(false)

private suspend inline fun <reified T> HttpResponse.successBody(operation: String): T {
    if (!status.isSuccess()) errorMessage(operation)
    return body()
}

/**
 * Spotify answered but will not give this app [operation]: development-mode Client IDs are refused
 * some catalogue endpoints. Callers show that plainly instead of a generic failure.
 */
class SpotifyRefusedException(val operation: String, status: Int) :
    SpotifyHttpException(status, "Spotify does not share $operation with this app (HTTP $status).")

/** Spotify answered with HTTP error [status] (a rate limit is [ProviderRateLimitedException] instead). */
open class SpotifyHttpException(val status: Int, message: String) : IllegalStateException(message)

/** Like [successBody], but a 403 becomes [SpotifyRefusedException]. */
private suspend inline fun <reified T> HttpResponse.refusableBody(operation: String): T {
    if (status.value == 403) throw SpotifyRefusedException(operation.removePrefix("Spotify ").lowercase(), status.value)
    return successBody(operation)
}

private suspend fun HttpResponse.requireSuccess(operation: String) {
    if (!status.isSuccess()) errorMessage(operation)
}

private suspend fun HttpResponse.errorMessage(operation: String): Nothing {
    val detail = runCatching { bodyAsText() }.getOrNull()?.takeIf { it.isNotBlank() }
    if (status.value == 429) {
        val retryAfter = headers[HttpHeaders.RetryAfter]
        val retryHint = retryAfter?.let(::spotifyRetryAfterHint).orEmpty()
        val message = if (detail != null && "QUOTA_EXCEEDED" in detail) {
            SPOTIFY_QUOTA_MESSAGE + retryHint
        } else {
            "$operation was rate limited by Spotify.$retryHint"
        }
        throw ProviderRateLimitedException(message, retryAfterMsOrNull())
    }
    throw SpotifyHttpException(status.value, "$operation failed (${status.value})${detail?.let { ": $it" }.orEmpty()}")
}

/** The `message` of a Web API error body. */
private val SPOTIFY_ERROR_MESSAGE = Regex(""""message"\s*:\s*"([^"]*)"""")

/** Retry-After in ms (delta-seconds form); null when absent or not numeric. */
private fun HttpResponse.retryAfterMsOrNull(): Long? =
    headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1_000)

/** Retry-After in ms (delta-seconds form); [defaultMs] when absent or not numeric. */
private fun HttpResponse.retryAfterMs(defaultMs: Long): Long {
    val seconds = headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        ?: return defaultMs
    return seconds * 1_000
}

private fun spotifyRetryAfterHint(value: String): String {
    val seconds = value.toLongOrNull()
    if (seconds == null) return " Spotify asked clients to retry after $value."
    val approximate = when {
        seconds >= 86_400 -> "about ${(seconds + 43_199) / 86_400} days"
        seconds >= 3_600 -> "about ${(seconds + 1_799) / 3_600} hours"
        seconds >= 60 -> "about ${(seconds + 29) / 60} minutes"
        else -> "$seconds seconds"
    }
    return " Spotify asked clients to retry after $seconds seconds ($approximate)."
}

private data class PendingLogin(
    val verifier: String,
    val state: String,
    val clientId: String,
    val redirectUri: String,
)

private data class ConnectPlaybackTarget(
    val deviceId: String,
    val hasActiveDevice: Boolean,
    val kainosLocal: Boolean = false,
    val deviceName: String? = null,
)

private fun SpotifyDevice.toConnectDeviceOrNull(): SpotifyConnectDevice? {
    val resolvedId = id?.takeIf { it.isNotBlank() } ?: return null
    return SpotifyConnectDevice(
        id = resolvedId,
        name = displayName(),
        type = type?.takeIf { it.isNotBlank() } ?: "Unknown",
        isActive = isActive,
        isRestricted = isRestricted,
        volumePercent = volumePercent,
    )
}

private fun SpotifyDevice.displayName(): String =
    name?.takeIf { it.isNotBlank() } ?: "Unknown device"

private fun requireSpotifyVolume(device: SpotifyDevice) {
    if (device.volumePercent == 0) {
        error(
            "Spotify volume is 0 on ${device.displayName()}. Raise the volume in Spotify, then try again.",
        )
    }
}

private fun selectedDeviceMissingMessage(
    selectedId: String,
    alternatives: List<SpotifyConnectDevice>,
): String {
    val available = alternatives.joinToString { "${it.name} (${it.type})" }
    return if (available.isNotEmpty()) {
        "The Spotify device saved in Settings is offline (id ${selectedId.take(8)}…). " +
            "Choose another device under Now Playing → Spotify output. Available now: $available."
    } else {
        "The Spotify device saved in Settings is offline. Open Spotify on this phone or another " +
            "Premium device, then refresh devices in Now Playing → Spotify output and select one."
    }
}

// #region agent log
private fun debugSpotifyLog(
    hypothesisId: String,
    location: String,
    message: String,
    data: Map<String, Any?>,
) {
    println("DBG[$hypothesisId] $location: $message $data")
}
// #endregion
