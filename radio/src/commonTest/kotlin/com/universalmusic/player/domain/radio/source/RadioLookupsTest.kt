package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.radio.RadioLookupCache
import io.ktor.http.HttpHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer

private const val DAY_MS = 24 * 60 * 60 * 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
class RadioLookupsTest {
    @Test
    fun metaBrainzIsAskedOnceASecondAndOthersFiveTimes() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }

        List(3) { async { rig.lookups.get(RadioHost.LISTENBRAINZ_LABS, "/a") } }.awaitAll()
        assertEquals(listOf(0L, 1_000L, 2_000L), rig.sentAtMs)

        rig.sentAtMs.clear()
        List(3) { async { rig.lookups.get(RadioHost.DEEZER, "/b") } }.awaitAll()
        assertEquals(listOf(0L, 200L, 400L), rig.sentAtMs.map { it - rig.sentAtMs.first() })
    }

    @Test
    fun aSlowHostDoesNotHoldUpAnother() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        rig.lookups.get(RadioHost.LISTENBRAINZ_LABS, "/a")
        rig.lookups.get(RadioHost.DEEZER, "/b")

        assertEquals(listOf(0L, 0L), rig.sentAtMs)
    }

    @Test
    fun aCancelledCallerGivesItsTurnAway() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        rig.lookups.get(RadioHost.LISTENBRAINZ_LABS, "/first")
        val given = launch { rig.lookups.get(RadioHost.LISTENBRAINZ_LABS, "/cancelled") }
        val next = launch { rig.lookups.get(RadioHost.LISTENBRAINZ_LABS, "/next") }
        runCurrent()
        given.cancelAndJoin()
        next.join()

        assertEquals(listOf("/first", "/next"), rig.paths)
        assertEquals(1_000L, rig.sentAtMs.last())
    }

    @Test
    fun aLongRetryAfterKeepsEveryCallerAwayUntilItIsOver() = runTest {
        var limited = true
        val rig = RadioLookupRig(this) { if (limited) failing(429, HttpHeaders.RetryAfter to "60") else json("[]") }

        assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.DEEZER, "/a") }
        limited = false
        delay(50_000)
        assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.DEEZER, "/a") }
        assertEquals(1, rig.requests.size)

        delay(10_000)
        rig.lookups.get(RadioHost.DEEZER, "/a")
        assertEquals(2, rig.requests.size)
    }

    @Test
    fun aShortRetryAfterIsWaitedOut() = runTest {
        var limited = true
        val rig = RadioLookupRig(this) { if (limited) failing(503, HttpHeaders.RetryAfter to "2") else json("[]") }
        assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.DEEZER, "/a") }
        limited = false

        rig.lookups.get(RadioHost.DEEZER, "/a")

        assertEquals(listOf(0L, 2_000L), rig.sentAtMs)
    }

    @Test
    fun aRateLimitIsUnderstoodAsADateAndAsListenBrainzWritesIt() = runTest {
        // The date is one minute after the rig's clock starts.
        for (header in listOf(HttpHeaders.RetryAfter to "Mon, 21 Sep 2026 14:14:20 GMT", "X-RateLimit-Reset-In" to "60", null)) {
            val rig = RadioLookupRig(this) { failing(429, *listOfNotNull(header).toTypedArray()) }
            assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.LISTENBRAINZ, "/a") }
            delay(20_000)
            assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.LISTENBRAINZ, "/a") }
            assertEquals(1, rig.requests.size, "asked again despite $header")
        }
    }

    @Test
    fun aHostThatDoesNotAnswerFailsAfterSixSeconds() = runTest {
        val rig = RadioLookupRig(this) { awaitCancellation() }

        val failure = assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.DEEZER, "/a") }

        assertFalse((failure as Throwable) is CancellationException)
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test
    fun anAnswerThatIsNotJsonFailsWithoutQuotingIt() = runTest {
        val rig = RadioLookupRig(this) { json("<html>Careless Whisper</html>") }

        val failure = assertFailsWith<RadioLookupException> { rig.lookups.get(RadioHost.DEEZER, "/a") }

        assertFalse("Careless" in failure.stackTraceToString())
    }

    @Test
    fun requestsCarryTheGenericUserAgent() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        rig.lookups.get(RadioHost.DEEZER, "/a")

        assertEquals(listOf("MusicRadio/1.0"), rig.requests.single().headers.getAll(HttpHeaders.UserAgent))
    }

    @Test
    fun anAnswerIsKeptThirtyDaysAndAMissSeven() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        var asked = 0
        suspend fun ask(key: String, answer: String?) =
            rig.lookups.remembered(key, String.serializer()) { asked++; answer }

        assertEquals("found", ask("hit", "found"))
        assertNull(ask("miss", null))
        delay(6 * DAY_MS)
        assertEquals("found", ask("hit", "other"))
        assertNull(ask("miss", "other"))
        assertEquals(2, asked)

        delay(2 * DAY_MS)
        assertEquals("other", ask("miss", "other"))
        assertEquals("found", ask("hit", "other"))
        assertEquals(3, asked)

        delay(23 * DAY_MS)
        assertEquals("other", ask("hit", "other"))
    }

    @Test
    fun neighboursAreKeptThreeDaysEvenWhenThereAreNone() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        var asked = 0
        suspend fun ask() = rig.lookups.rememberedNeighbours("n", String.serializer()) { asked++; emptyList() }

        ask()
        delay(2 * DAY_MS)
        ask()
        assertEquals(1, asked)
        delay(2 * DAY_MS)
        ask()
        assertEquals(2, asked)
    }

    @Test
    fun aFailureIsNeverKept() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }

        assertFailsWith<RadioLookupException> {
            rig.lookups.remembered("k", String.serializer()) { throw RadioLookupException("offline") }
        }

        assertTrue(rig.cache.stored.isEmpty())
        assertEquals("back", rig.lookups.remembered("k", String.serializer()) { "back" })
    }

    @Test
    fun anUnreadableSavedAnswerIsAskedAgain() = runTest {
        val rig = RadioLookupRig(this) { json("[]") }
        rig.cache.store("k", """{"from":"an older build"}""")

        assertEquals("new", rig.lookups.remembered("k", String.serializer()) { "new" })
        assertEquals("\"new\"", rig.cache.stored.getValue("k").first)
    }

    @Test
    fun aBrokenCacheStillLetsTheRadioAsk() = runTest {
        val broken = object : RadioLookupCache {
            override suspend fun find(key: String, maxAgeMs: Long) = error("disk full")
            override suspend fun store(key: String, answerJson: String?) = error("disk full")
        }
        val lookups = RadioLookupRig(this) { json("[]") }.lookups(broken)

        assertEquals("answer", lookups.remembered("k", String.serializer()) { "answer" })
    }

    @Test
    fun theSameQuestionAtTheSameTimeIsAskedOnce() = runTest {
        val lookups = RadioLookupRig(this) { json("[]") }.lookups(RadioLookupCache.None)
        var asked = 0

        val answers = List(3) {
            async { lookups.remembered("k", String.serializer()) { asked++; delay(100); "answer" } }
        }.awaitAll()

        assertEquals(List(3) { "answer" }, answers)
        assertEquals(1, asked)
    }

    @Test
    fun aWaitingCallerTakesOverWhenTheAskingOneIsCancelled() = runTest {
        val lookups = RadioLookupRig(this) { json("[]") }.lookups
        val started = CompletableDeferred<Unit>()
        val timedOut = launch {
            lookups.remembered("k", String.serializer()) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        val waiting = async { lookups.remembered("k", String.serializer()) { "answer" } }
        runCurrent()
        timedOut.cancelAndJoin()

        assertEquals("answer", waiting.await())
    }
}
