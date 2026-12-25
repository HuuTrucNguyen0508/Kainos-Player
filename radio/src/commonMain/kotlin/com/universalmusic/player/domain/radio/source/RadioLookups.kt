package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.radio.RadioLookupCache
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** A radio lookup that got no usable answer: "later", never "nothing". Names the host only, not the song. */
class RadioLookupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Public services the radio asks, each with the pace it is asked at. */
internal enum class RadioHost(val origin: String, val gapMs: Long) {
    LISTENBRAINZ_LABS("https://labs.api.listenbrainz.org", 1_000),
    LISTENBRAINZ("https://api.listenbrainz.org", 1_000),
    DEEZER("https://api.deezer.com", 200),
    YOUTUBE_MUSIC("https://music.youtube.com", 200),
}

/**
 * The one door to the radio's public metadata services: keeps to each host's pace, waits out its
 * Retry-After, remembers answers in [cache] and asks a question only once when several callers have
 * it at the same time. Create one and hand it to every source and finder, or the hosts see the
 * pace of each copy added up.
 */
class RadioLookups(
    private val http: HttpClient,
    private val cache: RadioLookupCache = RadioLookupCache.None,
    internal val clock: () -> Long = { currentTimeMillis() },
) {
    private val paces = RadioHost.entries.associateWith { HostPace(it, clock) }
    private val flights = SingleFlight()

    internal suspend fun get(host: RadioHost, path: String, parameters: Map<String, Any> = emptyMap()): JsonElement =
        send(host) {
            http.get(host.origin + path) {
                parameters.forEach { (name, value) -> parameter(name, value) }
                identify()
            }
        }

    internal suspend fun post(host: RadioHost, path: String, body: JsonElement): JsonElement = send(host) {
        http.post(host.origin + path) {
            identify()
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }
    }

    /** For a host that reports its limit inside a successful answer. */
    internal fun pause(host: RadioHost, forMs: Long) = paces.getValue(host).closeFor(forMs)

    /**
     * The answer kept under [key], or [ask]'s, which is then kept: [keepMs] for an answer, [missMs]
     * for a definite "not found" (null). A failure is never kept.
     */
    internal suspend fun <T : Any> remembered(
        key: String,
        serializer: KSerializer<T>,
        keepMs: Long = IDENTITY_MS,
        missMs: Long = MISS_MS,
        ask: suspend () -> T?,
    ): T? = flights.join(key) {
        val kept = recall(key, serializer, keepMs, missMs)
        if (kept != null) {
            kept.answer
        } else {
            ask().also { answer -> keep(key, answer?.let { JSON.encodeToString(serializer, it) }) }
        }
    }

    /** What a service suggests around one song. "Nothing" is an answer too, and as short-lived. */
    internal suspend fun <T : Any> rememberedNeighbours(
        key: String,
        serializer: KSerializer<T>,
        ask: suspend () -> List<T>,
    ): List<T> = remembered(key, ListSerializer(serializer), NEIGHBOURS_MS, NEIGHBOURS_MS, ask).orEmpty()

    private class Kept<T>(val answer: T?)

    private suspend fun <T : Any> recall(key: String, serializer: KSerializer<T>, keepMs: Long, missMs: Long): Kept<T>? =
        withoutCacheFailures {
            val recent = cache.find(key, missMs)
            if (recent != null && recent.answerJson == null) return@withoutCacheFailures Kept(null)
            val json = (recent ?: cache.find(key, keepMs))?.answerJson ?: return@withoutCacheFailures null
            // An answer an older build kept in another shape is asked again.
            Kept(JSON.decodeFromString(serializer, json))
        }

    private suspend fun keep(key: String, json: String?) {
        withoutCacheFailures { cache.store(key, json) }
    }

    /** The cache only saves requests, so a broken one must not silence the radio. */
    private suspend fun <R> withoutCacheFailures(block: suspend () -> R): R? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        PlaybackTrace.log(TAG, "lookup cache failed: ${failure::class.simpleName}")
        null
    }

    private suspend fun send(host: RadioHost, request: suspend () -> HttpResponse): JsonElement {
        val pace = paces.getValue(host)
        pace.awaitTurn()
        // Not HttpTimeout: the app's client is shared and allows 30 s, longer than a lane has.
        val body = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            val response = try {
                request()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw RadioLookupException("$host could not be reached: ${failure::class.simpleName}")
            }
            if (!response.status.isSuccess()) {
                response.askedPauseMs(clock())?.let(pace::closeFor)
                throw RadioLookupException("$host answered HTTP ${response.status.value}")
            }
            response.bodyAsText()
        } ?: throw RadioLookupException("$host did not answer within $REQUEST_TIMEOUT_MS ms")
        return try {
            JSON.parseToJsonElement(body)
        } catch (_: SerializationException) {
            // The parser's message quotes the answer, which names songs; the log is shared by hand.
            throw RadioLookupException("$host answered something that is not JSON")
        }
    }

    private fun HttpRequestBuilder.identify() {
        expectSuccess = false
        header(HttpHeaders.UserAgent, USER_AGENT)
    }

    internal companion object {
        const val TAG = "Radio"
        const val USER_AGENT = "MusicRadio/1.0"
        const val REQUEST_TIMEOUT_MS = 6_000L
        const val DAY_MS = 24 * 60 * 60 * 1_000L
        const val IDENTITY_MS = 30 * DAY_MS
        const val MISS_MS = 7 * DAY_MS
        const val NEIGHBOURS_MS = 3 * DAY_MS
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/** Wait after a 429 that did not say how long. */
private const val DEFAULT_PAUSE_MS = 30_000L

/**
 * How long the host asked to be left alone, null when it did not. Retry-After comes as seconds or as
 * a date; ListenBrainz sends X-RateLimit-Reset-In instead.
 */
private fun HttpResponse.askedPauseMs(nowMs: Long): Long? {
    val limited = status.value == 429
    if (!limited && status.value != 503) return null
    val retryAfter = headers[HttpHeaders.RetryAfter]?.trim()
    val asked = retryAfter?.toLongOrNull()?.times(1_000)
        ?: retryAfter?.let { date -> runCatching { date.fromHttpToGmtDate().timestamp - nowMs }.getOrNull() }
        ?: headers["X-RateLimit-Reset-In"]?.trim()?.toLongOrNull()?.takeIf { limited }?.times(1_000)
    return asked?.takeIf { it > 0 } ?: DEFAULT_PAUSE_MS.takeIf { limited }
}
