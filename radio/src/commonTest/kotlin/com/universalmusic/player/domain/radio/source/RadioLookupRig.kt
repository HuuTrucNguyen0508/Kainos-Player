package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioLookupCache
import com.universalmusic.player.domain.radio.RadioLookupCache.CachedLookup
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

@OptIn(ExperimentalCoroutinesApi::class)
/** Services that answer from [answer], on the test's virtual clock, and what they were asked. */
internal class RadioLookupRig(
    scope: TestScope,
    private val answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
) {
    private val scheduler = scope.testScheduler
    val clock: () -> Long = { START_MS + scheduler.currentTime }
    val requests = mutableListOf<HttpRequestData>()
    val sentAtMs = mutableListOf<Long>()
    val cache = MemoryLookupCache(clock)
    val lookups = lookups()

    val paths: List<String> get() = requests.map { it.url.encodedPath }

    fun body(index: Int): String = (requests[index].body as TextContent).text

    /** A later run of the app: same saved answers, nothing in memory. */
    fun lookups(cache: RadioLookupCache = this.cache) = RadioLookups(
        http = HttpClient(MockEngine) {
            engine {
                // On another thread the virtual clock would run into every timeout meanwhile.
                dispatcher = StandardTestDispatcher(scheduler)
                addHandler { request ->
                    requests += request
                    sentAtMs += scheduler.currentTime
                    answer(request)
                }
            }
        },
        cache = cache,
        clock = clock,
    )

    private companion object {
        const val START_MS = 1_790_000_000_000
    }
}

internal class MemoryLookupCache(private val clock: () -> Long) : RadioLookupCache {
    val stored = mutableMapOf<String, Pair<String?, Long>>()

    override suspend fun find(key: String, maxAgeMs: Long): CachedLookup? =
        stored[key]?.takeIf { clock() - it.second <= maxAgeMs }?.let { CachedLookup(it.first) }

    override suspend fun store(key: String, answerJson: String?) {
        stored[key] = answerJson to clock()
    }
}

internal fun MockRequestHandleScope.json(body: String): HttpResponseData = respond(body)

internal fun MockRequestHandleScope.failing(status: Int, vararg headers: Pair<String, String>): HttpResponseData =
    respond("", HttpStatusCode.fromValue(status), headersOf(*headers.map { it.first to listOf(it.second) }.toTypedArray()))

internal const val CARELESS_WHISPER_MS = 300_000L

internal fun localSong(
    title: String = "Careless Whisper",
    artist: String? = "George Michael",
    durationMs: Long? = CARELESS_WHISPER_MS,
    isrc: String? = null,
) = Track(
    canonicalId = "local:$title",
    title = title,
    artists = listOfNotNull(artist?.let { ArtistRef("artist-$it", it) }),
    durationMs = durationMs,
    isrc = isrc,
)

internal fun streamedSong(
    provider: ProviderId,
    id: String,
    title: String = "Careless Whisper",
    artist: String = "George Michael",
    durationMs: Long? = CARELESS_WHISPER_MS,
    isrc: String? = null,
    playable: Boolean = true,
) = Track(
    canonicalId = if (provider == ProviderId.SPOTIFY) "spotify:$id" else "yt:$id",
    title = title,
    artists = listOf(ArtistRef("artist-$artist", artist)),
    durationMs = durationMs,
    isrc = isrc,
    sources = listOf(
        PlaybackSource(provider, id, isPlayable = playable, handle = PlaybackHandle.ProviderPlayback(provider, id, durationMs)),
    ),
)
