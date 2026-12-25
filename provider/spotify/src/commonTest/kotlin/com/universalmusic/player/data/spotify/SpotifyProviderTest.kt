package com.universalmusic.player.data.spotify

import com.universalmusic.player.platform.SpotifyWebPlaybackHost
import com.universalmusic.player.platform.SpotifyWebPlaybackDevice
import com.universalmusic.player.platform.SpotifyWebPlaybackFailure
import com.universalmusic.player.platform.SpotifyWebPlaybackState
import com.universalmusic.player.platform.UnavailableSpotifyWebPlaybackHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CancellationException
import com.universalmusic.player.data.auth.AuthTokens
import com.universalmusic.player.data.auth.TokenStore
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.ProviderRateLimitedException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import io.ktor.serialization.JsonConvertException
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SpotifyProviderTest {
    @Test
    fun aRefusedPlaylistReadCarriesItsHttpStatus() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) {
            respond("""{"error":{"status":404,"message":"Resource not found"}}""", HttpStatusCode.NotFound)
        }

        val failure = assertFailsWith<SpotifyHttpException> { provider.getPlaylistTracks("editorial") }

        assertEquals(404, failure.status)
    }

    @Test
    fun volumeRespects429RetryAfterAndSliderLevel() = runTest {
        var now = 1000L
        val levels = mutableListOf<String?>()
        val provider = provider(TokenStoreFake(AuthTokens("access")), clock = { now }) { request ->
            levels += request.url.parameters["volume_percent"]
            respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
        }
        provider.setConnectVolume(0.35f)
        provider.setConnectVolume(0.8f)
        assertEquals(listOf<String?>("35"), levels)
        now += 30_000
        provider.setConnectVolume(1f)
        assertEquals(listOf<String?>("35", "100"), levels)
    }

    @Test
    fun nativeVolumeUsesTheInProcessReceiverWithoutHttp() = runTest {
        val volumes = mutableListOf<Float>()
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.Stopped)
            override suspend fun ensureDeviceReady(): SpotifyWebPlaybackDevice? = null
            override suspend fun shutdown() = Unit
            override suspend fun setVolume(volume: Float): Boolean { volumes += volume; return true }
        }
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { error("No HTTP expected") }
        provider.setConnectVolume(0.4f)
        assertEquals(listOf(0.4f), volumes)
    }

    private class DirectReceiverFake(
        private val loads: Boolean = true,
        private val onLoad: DirectReceiverFake.() -> Unit = {},
    ) : SpotifyWebPlaybackHost {
        val calls = mutableListOf<String>()
        override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.ConnectingSpotify)
        override val requiresStreamingScope: Boolean = false
        override var receiverGeneration: Long = 0L
        override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice(deviceName = "Kainos Player")
        override suspend fun shutdown() = Unit
        override suspend fun playTrack(trackId: String, positionMs: Long): Boolean {
            calls += "load $trackId" + if (positionMs > 0) " at $positionMs" else ""
            onLoad()
            return loads
        }
        override suspend fun pause(): Boolean { calls += "pause"; return true }
        override suspend fun resume(): Boolean { calls += "resume"; return true }
        override suspend fun seek(positionMs: Long): Boolean { calls += "seek $positionMs"; return true }
    }

    private fun connectHandler(requests: MutableList<String>): suspend io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData = { request ->
        requests += request.method.value + " " + request.url.encodedPath
        when (request.url.encodedPath) {
            "/v1/me/player/devices" -> respondJson(
                """{"devices":[{"id":"kainos-device","is_active":false,"is_restricted":false,"name":"Kainos Player","type":"Smartphone"}]}""",
            )
            else -> respond("", HttpStatusCode.NoContent)
        }
    }

    @Test
    fun inProcessReceiverLoadsAndControlsTheTrackWithoutHttp() = runTest {
        val host = DirectReceiverFake()
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { error("No HTTP expected: ${it.url}") }

        provider.startConnectPlayback("song")
        provider.pauseConnectPlayback()
        provider.resumeConnectPlayback(42_000)
        provider.seekConnectPlayback(90_000)

        assertEquals(listOf("load song", "pause", "resume", "seek 90000"), host.calls)
    }

    @Test
    fun failedDirectLoadFallsBackToConnectForStartAndTransport() = runTest {
        val host = DirectReceiverFake(loads = false)
        val requests = mutableListOf<String>()
        val provider = provider(TokenStoreFake(AuthTokens("access")), host, handler = connectHandler(requests))

        provider.startConnectPlayback("song")
        provider.pauseConnectPlayback()

        assertEquals(listOf("load song"), host.calls)
        assertEquals(
            listOf("GET /v1/me/player/devices", "PUT /v1/me/player", "PUT /v1/me/player/play", "PUT /v1/me/player/pause"),
            requests,
        )
    }

    @Test
    fun receiverRecoveredDuringDirectLoadStartsThroughConnect() = runTest {
        val host = DirectReceiverFake(onLoad = { receiverGeneration++ })
        val requests = mutableListOf<String>()
        val provider = provider(TokenStoreFake(AuthTokens("access")), host, handler = connectHandler(requests))

        provider.startConnectPlayback("song")

        assertEquals(listOf("GET /v1/me/player/devices", "PUT /v1/me/player", "PUT /v1/me/player/play"), requests)
    }

    /**
     * Through Connect, Spotify first restored its own stale copy of the song on the new receiver
     * and the play at the position opened it a second time; that copy stalled for 3 minutes
     * (phone trace of 2026-11-18 10:08).
     */
    @Test
    fun resumeAfterReceiverRecoveryReloadsAtThePausedPositionWithoutHttp() = runTest {
        val host = DirectReceiverFake()
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { error("No HTTP expected: ${it.url}") }

        provider.startConnectPlayback("song")
        host.receiverGeneration++
        provider.resumeConnectPlayback(42_000)
        provider.pauseConnectPlayback()

        assertEquals(listOf("load song", "load song at 42000", "pause"), host.calls)
    }

    @Test
    fun resumeAfterReceiverRecoveryFallsBackToConnectWhenTheReloadFails() = runTest {
        var loads = 0
        val host = DirectReceiverFake(loads = true, onLoad = { if (++loads > 1) receiverGeneration++ })
        val bodies = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val handler = connectHandler(requests)
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { request ->
            if (request.url.encodedPath == "/v1/me/player/play") {
                bodies += (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
            }
            handler(request)
        }

        provider.startConnectPlayback("song")
        host.receiverGeneration++
        provider.resumeConnectPlayback(42_000)

        assertEquals(listOf("load song", "load song at 42000"), host.calls)
        assertEquals(listOf("GET /v1/me/player/devices", "PUT /v1/me/player", "PUT /v1/me/player/play"), requests)
        assertTrue(bodies.single().contains("42000"))
    }

    @Test
    fun spotifyQualityDescribesAssumedDecodeWithoutLossless() {
        val quality = com.universalmusic.player.domain.model.spotifyPlaybackQuality
        assertEquals(com.universalmusic.player.domain.model.QualityConfidence.ASSUMED, quality.confidence)
        assertTrue(quality.label.contains("16-bit"))
        assertTrue(quality.label.contains("44.1 kHz"))
        assertEquals(false, quality.label.contains("Lossless"))
    }

    @Test
    fun webPlayerIsActivatedBeforeStartingTheTrack() = runTest {
        val requests = mutableListOf<String>()
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.Ready("web-device"))
            override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice("web-device")
            override suspend fun shutdown() = Unit
        }
        val provider = provider(TokenStoreFake(AuthTokens("access", scopes = listOf("streaming"))), host) { request ->
            requests += request.url.encodedPath
            respond("", HttpStatusCode.NoContent)
        }

        provider.startConnectPlayback("song")

        assertEquals(
            listOf("/v1/me/player", "/v1/me/player/play"),
            requests,
        )
    }

    @Test
    fun cancellingWebStartupDoesNotFallBackToExternalDevices() = runTest {
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.StartingHost)
            override suspend fun ensureDeviceReady(): SpotifyWebPlaybackDevice? = throw CancellationException("Track skipped")
            override suspend fun shutdown() = Unit
        }
        var requests = 0
        val provider = provider(TokenStoreFake(AuthTokens("access", scopes = listOf("streaming"))), host) {
            requests++
            respondJson("{}")
        }

        assertFailsWith<CancellationException> { provider.startConnectPlayback("song") }
        assertEquals(0, requests)
    }

    @Test
    fun nativeReceiverIsResolvedByNameWithoutUsingStreamingScope() = runTest {
        val requests = mutableListOf<String>()
        val transferBodies = mutableListOf<String>()
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.ConnectingSpotify)
            override val requiresStreamingScope: Boolean = false
            override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice(deviceName = "Kainos Player")
            override suspend fun shutdown() = Unit
        }
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { request ->
            requests += request.url.encodedPath + request.url.parameters.entries()
                .flatMap { (key, values) -> values.map { "$key=$it" } }
                .joinToString(prefix = "?", separator = "&")
            when (request.url.encodedPath) {
                "/v1/me/player/devices" -> respondJson(
                    """{"devices":[{"id":"other-speaker","is_active":true,"is_restricted":false,"name":"Kitchen","type":"Speaker"},{"id":"kainos-device","is_active":false,"is_restricted":false,"name":"Kainos Player","type":"Computer"}]}""",
                )
                "/v1/me/player" -> {
                    transferBodies += (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    respond("", HttpStatusCode.NoContent)
                }
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        provider.startConnectPlayback("song")

        assertEquals(
            listOf(
                "/v1/me/player/devices?",
                "/v1/me/player?",
                "/v1/me/player/play?device_id=kainos-device",
            ),
            requests,
        )
        assertTrue(transferBodies.single().contains("kainos-device"))
        assertTrue(!transferBodies.single().contains("other-speaker"))
    }

    @Test
    fun nativeReceiverAuthenticationFailureDoesNotLaunchExternalPlayback() = runTest {
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(
                SpotifyWebPlaybackState.Failed(SpotifyWebPlaybackFailure.LibrespotAuthenticationRequired),
            )
            override val requiresStreamingScope: Boolean = false
            override suspend fun ensureDeviceReady(): SpotifyWebPlaybackDevice? = null
            override suspend fun shutdown() = Unit
        }
        var requests = 0
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) {
            requests += 1
            respondJson("{}")
        }

        val failure = assertFailsWith<IllegalStateException> { provider.startConnectPlayback("song") }

        assertTrue(failure.message.orEmpty().contains("one-time librespot sign-in"))
        assertEquals(0, requests)
    }

    @Test
    fun namedReceiverPollStopsImmediatelyOnRateLimitAndShowsRetryDelay() = runTest {
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.ConnectingSpotify)
            override val requiresStreamingScope: Boolean = false
            override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice(deviceName = "Kainos Player")
            override suspend fun shutdown() = Unit
        }
        var requests = 0
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) {
            requests += 1
            respond(
                content = "rate limited",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf(HttpHeaders.RetryAfter, "69951"),
            )
        }

        val failure = assertFailsWith<IllegalStateException> { provider.startConnectPlayback("song") }

        assertEquals(1, requests)
        assertTrue(failure.message.orEmpty().contains("69951 seconds"))
        assertTrue(failure.message.orEmpty().contains("about 19 hours"))
    }

    @Test
    fun playlistFailureDoesNotDiscardLikedSongs() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) { request ->
            if (request.url.encodedPath.endsWith("/tracks")) {
                respondJson("""{"items":[{"track":{"id":"song","name":"Saved song"}}],"total":1,"next":null}""")
            } else {
                respond("", HttpStatusCode.ServiceUnavailable)
            }
        }

        val library = SpotifyLibraryRepository(MemorySpotifyLibraryStore(), provider, clock = { 1_000L })
        val result = library.refresh("me")

        assertEquals("Saved song", library.liked.value.single().title)
        assertTrue(result.liked.isSuccess)
        assertTrue(result.playlists.isFailure)
    }

    @Test
    fun likedSongsFailureDoesNotBlockPlaylists() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) { request ->
            if (request.url.encodedPath.endsWith("/tracks")) {
                respond("", HttpStatusCode.ServiceUnavailable)
            } else {
                respondJson("""{"items":[{"id":"playlist","name":"Saved playlist"}],"total":1,"next":null}""")
            }
        }

        val library = SpotifyLibraryRepository(MemorySpotifyLibraryStore(), provider, clock = { 1_000L })
        val result = library.refresh("me")

        assertTrue(result.liked.isFailure)
        assertEquals("Saved playlist", library.playlists.value.single().title)
    }

    @Test
    fun likedSongsCarryAddedAtAndPlaylistsTheirSnapshot() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) { request ->
            if (request.url.encodedPath.endsWith("/me/tracks")) {
                respondJson("""{"items":[{"added_at":"2026-11-10T08:00:00Z","track":{"id":"song","name":"Saved song"}},{"added_at":"2026-11-09T08:00:00Z","track":null}],"total":2,"next":null}""")
            } else {
                respondJson("""{"items":[{"id":"list","name":"Mix","snapshot_id":"snap-7","items":{"total":4}}],"total":1,"next":null}""")
            }
        }

        val page = provider.likedSongsPage(0)
        val heads = provider.libraryPlaylistHeads()

        assertEquals(listOf("song" to "2026-11-10T08:00:00Z", null to "2026-11-09T08:00:00Z"), page.entries.map { it.spotifyTrackId to it.addedAt })
        assertEquals("Saved song", page.entries.first().track?.title)
        assertEquals(null, page.entries.last().track)
        assertEquals(2 to false, page.total to page.hasMore)
        assertEquals("snap-7", heads.single().snapshotId)
        assertEquals(4, heads.single().playlist.trackCount)
    }

    @Test
    fun libraryLoadsPlaylistsWithoutCoverImages() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) {
            respondJson("""{"items":[{"id":"no-cover","name":"Playlist without cover","images":null,"items":{"total":3}}],"total":1,"next":null}""")
        }

        val playlists = provider.getUserPlaylists()

        assertEquals(1, playlists.size)
        assertEquals("no-cover", playlists.single().source.providerEntityId)
        kotlin.test.assertNull(playlists.single().artwork)
    }

    @Test
    fun loginRejectsWrongStateBeforeTokenExchange() = runTest {
        var requests = 0
        val provider = provider(TokenStoreFake()) {
            requests++
            respondJson("{}")
        }
        val session = provider.beginLogin()

        val failure = assertFailsWith<IllegalArgumentException> {
            provider.completeLogin("http://127.0.0.1:43821/callback?code=code&state=wrong")
        }

        assertTrue(failure.message.orEmpty().contains("state"))
        assertEquals(0, requests)
        assertEquals("S256", queryParam(session.authorizationUrl, "code_challenge_method"))
        assertEquals(43, queryParam(session.authorizationUrl, "code_challenge")?.length)
        assertTrue(queryParam(session.authorizationUrl, "scope").orEmpty().contains("streaming"))
    }

    @Test
    fun loginDecodesCallbackAndPersistsTokens() = runTest {
        val store = TokenStoreFake()
        val bodies = mutableListOf<String>()
        val provider = provider(store) { request ->
            when (request.url.encodedPath) {
                "/api/token" -> {
                    bodies += (request.body as OutgoingContent.ByteArrayContent)
                        .bytes()
                        .decodeToString()
                    respondJson("""{"access_token":"access","refresh_token":"refresh","expires_in":3600}""")
                }
                "/v1/me" -> respondJson("""{"id":"user","product":"premium"}""")
                else -> error("Unexpected request ${request.url}")
            }
        }
        val session = provider.beginLogin()
        val state = queryParam(session.authorizationUrl, "state")

        provider.completeLogin("http://127.0.0.1:43821/callback?code=a%2Bb&state=$state")

        assertEquals("access", store.value?.accessToken)
        assertEquals("refresh", store.value?.refreshToken)
        assertTrue(provider.isAuthenticated())
        assertTrue(bodies.single().contains("a%2Bb"))
    }

    @Test
    fun searchUsesCurrentLimitAndIgnoresNullPlaylistEntries() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        var limit: String? = null
        val provider = provider(store) { request ->
            limit = request.url.parameters["limit"]
            respondJson(
                """{
                    "tracks":{"items":[],"total":0},
                    "albums":{"items":[],"total":0},
                    "artists":{"items":[],"total":0},
                    "playlists":{"items":[null,{"id":"","name":"Broken"},{"id":"p1","name":"Mix","items":{"total":7}}],"total":3}
                }""",
            )
        }

        val result = provider.search("ambient")

        assertEquals("10", limit)
        assertEquals(listOf("Mix"), result.playlists.map { it.title })
        assertEquals(7, result.playlists.single().trackCount)
    }

    @Test
    fun libraryReadsEveryPage() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val offsets = mutableListOf<String?>()
        val provider = provider(store) { request ->
            offsets += request.url.parameters["offset"]
            val offset = request.url.parameters["offset"]
            val next = if (offset == "0") "\"https://api.spotify.com/v1/me/tracks?offset=1\"" else "null"
            val id = if (offset == "0") "first" else "second"
            respondJson(
                """{"items":[{"track":{"id":"$id","name":"$id"}}],"total":2,"next":$next}""",
            )
        }

        val tracks = provider.getLibraryTracks()

        assertEquals("0,1", offsets.joinToString(","))
        assertEquals(listOf("first", "second"), tracks.map { it.title })
    }

    @Test
    fun playlistItemsPaginateAndSkipNullEntries() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val offsets = mutableListOf<String?>()
        val provider = provider(store) { request ->
            assertTrue(request.url.encodedPath.endsWith("/playlists/dw/items"))
            assertEquals("track", request.url.parameters["additional_types"])
            offsets += request.url.parameters["offset"]
            val offset = request.url.parameters["offset"]
            if (offset == "0") {
                respondJson(
                    """{"items":[{"item":{"id":"a","name":"One","type":"track","track":true}},{"item":null}],"total":3,"next":"https://api.spotify.com/v1/playlists/dw/items?offset=2"}""",
                )
            } else {
                respondJson(
                    """{"items":[{"item":{"id":"b","name":"Two","type":"track","track":true}}],"total":3,"next":null}""",
                )
            }
        }

        val tracks = provider.getPlaylistTracks("dw")

        assertEquals("0,2", offsets.joinToString(","))
        assertEquals(listOf("One", "Two"), tracks.map { it.title })
    }

    @Test
    fun playlistPagesCarryTheNextOffsetAndTotal() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) { request ->
            assertTrue(request.url.encodedPath.endsWith("/playlists/mix/items"))
            assertEquals("50", request.url.parameters["limit"])
            when (request.url.parameters["offset"]) {
                "0" -> respondJson(
                    """{"items":[{"item":{"id":"a","name":"One","type":"track"}},{"item":null}],"total":3,"next":"https://api.spotify.com/v1/playlists/mix/items?offset=2&limit=50"}""",
                )
                "2" -> respondJson("""{"items":[{"item":{"id":"b","name":"Two","type":"track"}}],"total":3,"next":null}""")
                else -> error("Unexpected offset ${request.url.parameters["offset"]}")
            }
        }

        val first = provider.getPlaylistTracksPage("mix", null)
        assertEquals(listOf("One"), first.tracks.map { it.title })
        assertEquals("2", first.next)
        assertEquals(3, first.total)

        val last = provider.getPlaylistTracksPage("mix", first.next)
        assertEquals(listOf("Two"), last.tracks.map { it.title })
        assertEquals(null, last.next)
    }

    @Test
    fun aLocalFileInAPlaylistIsSkippedWithoutFailingThePage() = runTest {
        // Spotify describes a local file with null ids (seen on the phone for a real playlist).
        val local = """{"item":{"album":{"id":null,"name":"","artists":[],"images":[]},"artists":[{"id":null,"name":"Someone"}],""" +
            """"id":null,"is_local":true,"name":"home recording","type":"track","uri":"spotify:local:Someone::home+recording:200"}}"""
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) {
            respondJson("""{"items":[{"item":{"id":"a","name":"One","type":"track"}},$local,{"item":{"id":"b","name":"Two","type":"track"}}],"total":3,"next":null}""")
        }

        val page = provider.getPlaylistTracksPage("mixed", null)

        assertEquals(listOf("One", "Two"), page.tracks.map { it.title })
        assertEquals(3, page.total)
    }

    @Test
    fun aPodcastEpisodeInAPlaylistIsSkipped() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) {
            respondJson("""{"items":[{"item":{"id":"ep","name":"An episode","type":"episode"}},{"item":{"id":"a","name":"One","type":"track"}}],"total":2,"next":null}""")
        }

        assertEquals(listOf("One"), provider.getPlaylistTracksPage("pod", null).tracks.map { it.title })
    }

    @Test
    fun aCatalogueTrackThatNoLongerParsesStillFailsThePage() = runTest {
        // A real track missing a required field means Spotify changed its payload: say so, do not hide it.
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) {
            respondJson("""{"items":[{"item":{"id":"a","type":"track"}}],"total":1,"next":null}""")
        }

        val failure = assertFailsWith<JsonConvertException> { provider.getPlaylistTracksPage("changed", null) }
        assertTrue(failure.cause is SerializationException, "a decode failure, not something else")
    }

    @Test
    fun playlistItemsAcceptLegacyTrackFieldIfPresent() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) { request ->
            assertTrue(request.url.encodedPath.endsWith("/playlists/legacy/items"))
            respondJson(
                """{"items":[{"track":{"id":"legacy","name":"Legacy Track"}}],"total":1,"next":null}""",
            )
        }

        val tracks = provider.getPlaylistTracks("legacy")

        assertEquals(listOf("Legacy Track"), tracks.map { it.title })
    }

    @Test
    fun librarySkipsDelistedTracksWithEmptyMetadata() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) {
            respondJson(
                """
                {"items":[
                  {"track":null},
                  {"track":{"id":"gone","name":"","duration_ms":0,"artists":[{"id":"0LyfQWJT6nXafLPZqxe9Of","name":""}],"album":{"id":"a","name":"","images":[]}}},
                  {"track":{"id":"keep","name":"Keep Me","duration_ms":120000,"artists":[{"id":"a1","name":"Artist"}]}}
                ],"total":3,"next":null}
                """.trimIndent(),
            )
        }

        val tracks = provider.getLibraryTracks()

        assertEquals(listOf("Keep Me"), tracks.map { it.title })
        assertEquals(listOf("spotify:keep"), tracks.map { it.canonicalId })
    }

    @Test
    fun explicitPlayAfterReceiverRecoveryRediscoversAndRestartsAtSavedPosition() = runTest {
        var generation = 0L
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.ConnectingSpotify)
            override val requiresStreamingScope = false
            override val receiverGeneration get() = generation
            override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice(deviceName = "Kainos Player Android")
            override suspend fun shutdown() = Unit
        }
        val plays = mutableListOf<Pair<String?, String>>()
        var discoveries = 0
        val provider = provider(TokenStoreFake(AuthTokens("access")), host) { request ->
            when (request.url.encodedPath) {
                "/v1/me/player/devices" -> {
                    discoveries++
                    val id = if (generation == 0L) "retired" else "replacement"
                    respondJson("""{"devices":[{"id":"$id","name":"Kainos Player Android","is_active":false}]}""")
                }
                "/v1/me/player/play" -> {
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    plays += request.url.parameters["device_id"] to body
                    respond("", HttpStatusCode.NoContent)
                }
                else -> respond("", HttpStatusCode.NoContent)
            }
        }
        provider.startConnectPlayback("song")
        generation++
        assertEquals(1, plays.size, "recovery must not autoplay")
        provider.resumeConnectPlayback(12_345)
        assertEquals("replacement", plays.last().first, "Play must not target the retired receiver")
        assertEquals(2, discoveries)
        val restart = Json.parseToJsonElement(plays.last().second).toString()
        assertTrue(restart.contains("spotify:track:song"))
        assertTrue(restart.contains("\"position_ms\":12345"), restart)
        provider.resumeConnectPlayback(15_000)
        assertEquals(2, discoveries, "ordinary resume must not rediscover or poll")
        assertEquals("", plays.last().second, "ordinary resume keeps the receiver's current track")
    }

    @Test
    fun recoveryDuringPlaysTokenFetchStillTargetsTheReplacementReceiver() = runTest {
        var generation = 0L
        val host = object : SpotifyWebPlaybackHost {
            override val state = MutableStateFlow<SpotifyWebPlaybackState>(SpotifyWebPlaybackState.ConnectingSpotify)
            override val requiresStreamingScope = false
            override val receiverGeneration get() = generation
            override suspend fun ensureDeviceReady() = SpotifyWebPlaybackDevice(deviceName = "Kainos Player Android")
            override suspend fun shutdown() = Unit
        }
        var recoverOnNextRead = false
        val tokens = TokenStoreFake(AuthTokens("access")).apply {
            onRead = { if (recoverOnNextRead) { recoverOnNextRead = false; generation++ } }
        }
        val plays = mutableListOf<Pair<String?, String>>()
        val provider = provider(tokens, host) { request ->
            when (request.url.encodedPath) {
                "/v1/me/player/devices" -> {
                    val id = if (generation == 0L) "retired" else "replacement"
                    respondJson("""{"devices":[{"id":"$id","name":"Kainos Player Android","is_active":false}]}""")
                }
                "/v1/me/player/play" -> {
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    plays += request.url.parameters["device_id"] to body
                    respond("", HttpStatusCode.NoContent)
                }
                else -> respond("", HttpStatusCode.NoContent)
            }
        }
        provider.startConnectPlayback("song")
        recoverOnNextRead = true
        provider.resumeConnectPlayback(12_345)
        assertEquals("replacement", plays.last().first, "Play must not go out without the replacement receiver")
        assertTrue(plays.last().second.contains("spotify:track:song"), plays.last().second)
    }

    @Test
    fun connectControlsUsePlayerEndpoints() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val requests = mutableListOf<String>()
        val provider = provider(store) { request ->
            requests += request.url.encodedPath + request.url.parameters.entries()
                .flatMap { (key, values) -> values.map { "$key=$it" } }
                .joinToString(prefix = "?", separator = "&")
            when (request.url.encodedPath) {
                "/v1/me/player/devices" -> respondJson(
                    """{"devices":[{"id":"desk","is_active":true,"is_restricted":false,"name":"PC","type":"Computer"}]}""",
                )
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        provider.startConnectPlayback("track")
        provider.pauseConnectPlayback()
        provider.resumeConnectPlayback()
        provider.seekConnectPlayback(12_345)

        assertEquals("/v1/me/player/devices?", requests[0])
        assertEquals("/v1/me/player/play?device_id=desk", requests[1])
        assertEquals("/v1/me/player/pause?device_id=desk", requests[2])
        assertEquals("/v1/me/player/play?device_id=desk", requests[3])
        assertEquals("/v1/me/player/seek?position_ms=12345&device_id=desk", requests[4])
    }

    @Test
    fun explicitDeviceRoutesAwayFromRemoteActiveSpeakerAndKeepsControlsOnPhone() = runTest {
        val requests = mutableListOf<String>()
        val transferBodies = mutableListOf<String>()
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
            selectedPlaybackDeviceId = { "phone" },
        ) { request ->
            requests += request.method.value + " " + request.url.encodedPath + request.url.parameters.entries()
                .flatMap { (key, values) -> values.map { "$key=$it" } }
                .joinToString(prefix = "?", separator = "&")
            when {
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player/devices" -> respondJson(
                    """{"devices":[{"id":"speaker","is_active":true,"is_restricted":false,"name":"Kitchen","type":"Speaker","volume_percent":35},{"id":"phone","is_active":false,"is_restricted":false,"name":"Pixel","type":"Smartphone","volume_percent":60}]}""",
                )
                request.method == HttpMethod.Put && request.url.encodedPath == "/v1/me/player" -> {
                    transferBodies += (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    respond("", HttpStatusCode.NoContent)
                }
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player" -> respondJson(
                    """{"device":{"id":"phone","name":"Pixel","type":"Smartphone","volume_percent":60},"item":{"id":"track"},"is_playing":true}""",
                )
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        provider.startConnectPlayback("track")
        provider.pauseConnectPlayback()
        provider.resumeConnectPlayback()
        provider.seekConnectPlayback(12_345)

        assertEquals(
            listOf(
                "GET /v1/me/player/devices?",
                "PUT /v1/me/player?",
                "PUT /v1/me/player/play?device_id=phone",
                "GET /v1/me/player?",
                "PUT /v1/me/player/pause?device_id=phone",
                "PUT /v1/me/player/play?device_id=phone",
                "PUT /v1/me/player/seek?position_ms=12345&device_id=phone",
            ),
            requests,
        )
        assertTrue(transferBodies.single().contains("phone"))
        assertTrue(!transferBodies.single().contains("speaker"))
    }

    @Test
    fun explicitDeviceRequiresASelectionBeforeCallingSpotify() = runTest {
        var requests = 0
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
        ) {
            requests += 1
            respondJson("{}")
        }

        val failure = assertFailsWith<IllegalStateException> {
            provider.startConnectPlayback("track")
        }

        assertTrue(failure.message.orEmpty().contains("Spotify output"))
        assertEquals(0, requests)
    }

    @Test
    fun explicitDeviceStartsSpotifyAndWaitsForTheExactStoredDevice() = runTest {
        var deviceRequests = 0
        var clientStarts = 0
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
            selectedPlaybackDeviceId = { "phone" },
            startConnectClient = {
                clientStarts += 1
                true
            },
        ) { request ->
            when {
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player/devices" -> {
                    deviceRequests += 1
                    if (deviceRequests == 1) {
                        respondJson("""{"devices":[]}""")
                    } else {
                        respondJson(
                            """{"devices":[{"id":"phone","is_active":false,"is_restricted":false,"name":"Pixel","type":"Smartphone","volume_percent":50}]}""",
                        )
                    }
                }
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player" -> respondJson(
                    """{"device":{"id":"phone","name":"Pixel","type":"Smartphone","volume_percent":50},"item":{"id":"track"},"is_playing":true}""",
                )
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        provider.startConnectPlayback("track")

        assertEquals(1, clientStarts)
        assertEquals(2, deviceRequests)
    }

    @Test
    fun explicitDeviceFailsFastWithAlternativesWhenSelectedDeviceIsOffline() = runTest {
        var clientStarts = 0
        var deviceRequests = 0
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
            selectedPlaybackDeviceId = { "phone" },
            startConnectClient = {
                clientStarts += 1
                true
            },
        ) { request ->
            when {
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player/devices" -> {
                    deviceRequests += 1
                    respondJson(
                        """{"devices":[{"id":"speaker","is_active":true,"is_restricted":false,"name":"Kitchen","type":"Speaker","volume_percent":35}]}""",
                    )
                }
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        val failure = assertFailsWith<IllegalStateException> {
            provider.startConnectPlayback("track")
        }

        assertEquals(0, clientStarts)
        assertEquals(1, deviceRequests)
        assertTrue(failure.message.orEmpty().contains("Kitchen"))
        assertTrue(failure.message.orEmpty().contains("Spotify output"))
    }

    @Test
    fun explicitDeviceRequiresPlaybackConfirmedOnSelectedDevice() = runTest {
        var confirmationRequests = 0
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
            selectedPlaybackDeviceId = { "phone" },
        ) { request ->
            when {
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player/devices" -> respondJson(
                    """{"devices":[{"id":"phone","is_active":true,"is_restricted":false,"name":"Pixel","type":"Smartphone","volume_percent":60}]}""",
                )
                request.method == HttpMethod.Get && request.url.encodedPath == "/v1/me/player" -> {
                    confirmationRequests += 1
                    respondJson(
                        """{"device":{"id":"speaker","name":"Kitchen","type":"Speaker","volume_percent":35},"item":{"id":"track"},"is_playing":true}""",
                    )
                }
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        val failure = assertFailsWith<IllegalStateException> {
            provider.startConnectPlayback("track")
        }

        assertTrue(failure.message.orEmpty().contains("Pixel"))
        assertTrue(failure.message.orEmpty().contains("not confirmed"))
        assertEquals(3, confirmationRequests)
    }

    @Test
    fun explicitDeviceReportsMutedSpotifyVolumeBeforePlayback() = runTest {
        var playbackWrites = 0
        val provider = provider(
            store = TokenStoreFake(AuthTokens("access")),
            requireExplicitPlaybackDevice = true,
            selectedPlaybackDeviceId = { "phone" },
        ) { request ->
            if (request.method == HttpMethod.Get) {
                respondJson(
                    """{"devices":[{"id":"phone","is_active":true,"is_restricted":false,"name":"Pixel","type":"Smartphone","volume_percent":0}]}""",
                )
            } else {
                playbackWrites += 1
                respond("", HttpStatusCode.NoContent)
            }
        }

        val failure = assertFailsWith<IllegalStateException> {
            provider.startConnectPlayback("track")
        }

        assertTrue(failure.message.orEmpty().contains("volume is 0"))
        assertEquals(0, playbackWrites)
    }

    @Test
    fun connectPlaybackTransfersWhenNoDeviceIsActive() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val requests = mutableListOf<String>()
        val provider = provider(store) { request ->
            requests += request.url.encodedPath + request.url.parameters.entries()
                .flatMap { (key, values) -> values.map { "$key=$it" } }
                .joinToString(prefix = "?", separator = "&")
            when (request.url.encodedPath) {
                "/v1/me/player/devices" -> respondJson(
                    """{"devices":[{"id":"desk","is_active":false,"is_restricted":false,"name":"PC","type":"Computer"},{"id":"echo","is_active":false,"is_restricted":false,"name":"Echo","type":"Speaker"}]}""",
                )
                else -> respond("", HttpStatusCode.NoContent)
            }
        }

        provider.startConnectPlayback("track")

        assertEquals(
            listOf(
                "/v1/me/player/devices?",
                "/v1/me/player?",
                "/v1/me/player/play?device_id=desk",
            ),
            requests,
        )
    }

    @Test
    fun connectPlaybackFailsClearlyWhenNoDevicesExist() = runTest {
        val store = TokenStoreFake(AuthTokens("access"))
        val provider = provider(store) { request ->
            assertEquals("/v1/me/player/devices", request.url.encodedPath)
            respondJson("""{"devices":[]}""")
        }

        val error = runCatching { provider.startConnectPlayback("track") }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error.message!!.contains("No Spotify Connect device found"))
    }

    @Test
    fun startupConfigOverridePreservesSavedSession() = runTest {
        val saved = AuthTokens("saved-access", refreshToken = "saved-refresh")
        val store = TokenStoreFake(saved)
        val provider = provider(store) { request ->
            assertEquals("/v1/me", request.url.encodedPath)
            respondJson("""{"id":"user"}""")
        }

        val signedOut = provider.updateConfig(
            AppConfig(
                spotifyClientId = "saved-client-id",
                spotifyRedirectUri = "http://127.0.0.1:43821/callback",
            ),
            clearSessionOnChange = false,
        )

        assertEquals(saved, store.value)
        assertTrue(provider.isAuthenticated())
        // The account's saved library is kept with the session: only a sign-out clears it.
        assertEquals(false, signedOut)
    }

    @Test
    fun aNewClientIdFromSettingsSignsOut() = runTest {
        val store = TokenStoreFake(AuthTokens("saved-access", refreshToken = "saved-refresh"))
        val provider = provider(store) { respond("", HttpStatusCode.Unauthorized) }

        val signedOut = provider.updateConfig(
            AppConfig(spotifyClientId = "new-client-id", spotifyRedirectUri = "http://127.0.0.1:43821/callback"),
        )

        assertEquals(true, signedOut)
        assertEquals(null, store.value)
        val unchanged = provider.updateConfig(
            AppConfig(spotifyClientId = "new-client-id", spotifyRedirectUri = "http://127.0.0.1:43821/callback"),
        )
        assertEquals(false, unchanged)
    }

    @Test
    fun refreshInFlightDuringLogoutDoesNotPersistTokens() = runTest {
        val store = TokenStoreFake(AuthTokens("stale", refreshToken = "refresh", expiresAtEpochMs = 0L))
        val refreshStarted = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val provider = provider(store) { request ->
            assertEquals("/api/token", request.url.encodedPath)
            refreshStarted.complete(Unit)
            releaseRefresh.await()
            respondJson("""{"access_token":"fresh","refresh_token":"fresh-refresh","expires_in":3600}""")
        }

        val refresh = async { runCatching { provider.validAccessToken() } }
        refreshStarted.await()
        // UNDISPATCHED: logout bumps its generation before the refresh response lands.
        val logout = launch(start = CoroutineStart.UNDISPATCHED) { provider.logout() }
        releaseRefresh.complete(Unit)
        logout.join()

        assertTrue(refresh.await().isFailure)
        assertEquals(null, store.value)
        assertEquals(0, store.writes)
        assertEquals(false, provider.isAuthenticated())
    }

    @Test
    fun restoreAndAccessTokenShareOneRefresh() = runTest {
        val store = TokenStoreFake(AuthTokens("stale", refreshToken = "refresh", expiresAtEpochMs = 0L))
        var refreshes = 0
        val provider = provider(store) { request ->
            when (request.url.encodedPath) {
                "/api/token" -> {
                    refreshes++
                    respondJson("""{"access_token":"fresh","expires_in":3600}""")
                }
                "/v1/me" -> respondJson("""{"id":"user"}""")
                else -> error("Unexpected request ${request.url}")
            }
        }

        val restore = launch { provider.restore() }
        val token = provider.validAccessToken()
        restore.join()

        assertEquals("fresh", token)
        assertEquals(1, refreshes)
        assertEquals("refresh", store.value?.refreshToken)
        assertTrue(provider.isAuthenticated())
    }

    @Test
    fun observerRateLimitHonoursRetryAfterBeforePollingAgain() = runTest {
        var now = 1_000L
        var requests = 0
        var limited = true
        val provider = provider(TokenStoreFake(AuthTokens("access")), clock = { now }) { request ->
            assertEquals("/v1/me/player", request.url.encodedPath)
            requests++
            if (limited) {
                respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
            } else {
                respondJson("""{"is_playing":true,"progress_ms":42,"item":{"id":"song","name":"Song"}}""")
            }
        }

        assertEquals(null, provider.observeConnectPlayback())
        assertEquals(1, requests)
        limited = false
        now += 9_999
        assertEquals(null, provider.observeConnectPlayback())
        assertEquals(1, requests)

        now += 1
        val observed = provider.observeConnectPlayback()
        assertEquals(2, requests)
        assertEquals(true, observed?.isPlaying)
        assertEquals("song", observed?.trackId)
    }

    @Test
    fun observerRateLimitWithoutRetryAfterUsesDefaultCooldown() = runTest {
        var now = 1_000L
        var requests = 0
        val provider = provider(TokenStoreFake(AuthTokens("access")), clock = { now }) {
            requests++
            respond("", HttpStatusCode.TooManyRequests)
        }

        assertEquals(null, provider.observeConnectPlayback())
        now += 29_000
        assertEquals(null, provider.observeConnectPlayback())
        assertEquals(1, requests)
        now += 1_000
        assertEquals(null, provider.observeConnectPlayback())
        assertEquals(2, requests)
    }

    @Test
    fun aRateLimitedSearchAlsoHoldsBackTrackLookupsUntilRetryAfterPassed() = runTest {
        var now = 1_000L
        val paths = mutableListOf<String>()
        val provider = provider(TokenStoreFake(AuthTokens("access")), clock = { now }) { request ->
            paths += request.url.encodedPath
            if (request.url.encodedPath.endsWith("/search")) {
                respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "120"))
            } else {
                respondJson("""{"id":"song","name":"Song"}""")
            }
        }

        assertFailsWith<ProviderRateLimitedException> { provider.search("song") }
        now += 60_000
        val held = assertFailsWith<ProviderRateLimitedException> { provider.getTrack("song") }
        assertEquals(60_000L, held.retryAfterMs)
        assertTrue("about 1 minutes" in held.message.orEmpty(), held.message)
        assertFailsWith<ProviderRateLimitedException> { provider.search("song") }
        assertEquals(listOf("/v1/search"), paths)

        now += 60_000
        assertEquals("spotify:song", provider.getTrack("song")?.canonicalId)
    }

    @Test
    fun aRateLimitedSearchDoesNotStopThePlaybackObserver() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) { request ->
            if (request.url.encodedPath.endsWith("/search")) {
                respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "120"))
            } else {
                respondJson("""{"is_playing":true,"progress_ms":42,"item":{"id":"song","name":"Song"}}""")
            }
        }

        assertFailsWith<ProviderRateLimitedException> { provider.search("song") }

        assertEquals("song", provider.observeConnectPlayback()?.trackId)
    }

    @Test
    fun aRateLimitDuringPlaybackHoldsBackSearches() = runTest {
        var requests = 0
        val provider = provider(TokenStoreFake(AuthTokens("access"))) {
            requests++
            respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
        }
        provider.observeConnectPlayback()

        assertFailsWith<ProviderRateLimitedException> { provider.search("song") }

        assertEquals(1, requests)
    }

    @Test
    fun aTrackSpotifyNoLongerHasIsNullNotAFailure() = runTest {
        val provider = provider(TokenStoreFake(AuthTokens("access"))) { respond("", HttpStatusCode.NotFound) }

        assertEquals(null, provider.getTrack("gone"))
    }

    private fun provider(
        store: TokenStoreFake,
        webPlayback: SpotifyWebPlaybackHost = UnavailableSpotifyWebPlaybackHost,
        requireExplicitPlaybackDevice: Boolean = false,
        selectedPlaybackDeviceId: () -> String? = { null },
        startConnectClient: suspend () -> Boolean = { false },
        clock: () -> Long = { 1_000L },
        handler: suspend io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ): SpotifyProvider {
        val client = HttpClient(MockEngine(handler)) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
        return SpotifyProvider(
            http = client,
            tokens = store,
            initialConfig = AppConfig(
                spotifyClientId = "client-id",
                spotifyRedirectUri = "http://127.0.0.1:43821/callback",
            ),
            clock = clock,
            webPlayback = webPlayback,
            requireExplicitPlaybackDevice = requireExplicitPlaybackDevice,
            selectedPlaybackDeviceId = selectedPlaybackDeviceId,
            startConnectClient = startConnectClient,
        )
    }

    private fun io.ktor.client.engine.mock.MockRequestHandleScope.respondJson(body: String) = respond(
        content = body,
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
    )
}

private class TokenStoreFake(initial: AuthTokens? = null) : TokenStore {
    var value: AuthTokens? = initial
    var writes = 0
    var onRead: () -> Unit = {}

    override suspend fun read(provider: ProviderId): AuthTokens? = value.also { onRead() }

    override suspend fun write(provider: ProviderId, tokens: AuthTokens) {
        writes++
        value = tokens
    }

    override suspend fun clear(provider: ProviderId) {
        value = null
    }
}
