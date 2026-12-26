package com.universalmusic.player.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.universalmusic.player.domain.radio.RadioLookupCache.CachedLookup
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val DAY_MS = 24 * 60 * 60 * 1_000L

class DbRadioLookupCacheTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { KainosDatabase.Schema.create(it) }
    private var now = 100 * DAY_MS
    private fun cache() = DbRadioLookupCache(KainosStorage(openDriver = { driver }, clock = { 0 }), clock = { now })

    @Test
    fun anAnswerSurvivesARestart() = runTest {
        cache().store("deezer:1", """{"id":3098}""")

        assertEquals(CachedLookup("""{"id":3098}"""), cache().find("deezer:1", DAY_MS))
    }

    @Test
    fun aRememberedMissIsNotTheSameAsNeverAsked() = runTest {
        cache().store("asked", null)

        assertEquals(CachedLookup(null), cache().find("asked", DAY_MS))
        assertNull(cache().find("never", DAY_MS))
    }

    @Test
    fun anAnswerOlderThanTheCallerAcceptsIsNotFound() = runTest {
        val cache = cache()
        cache.store("k", "1")
        now += 2 * DAY_MS

        assertEquals(CachedLookup("1"), cache.find("k", 2 * DAY_MS))
        assertNull(cache.find("k", 2 * DAY_MS - 1))
    }

    @Test
    fun askingAgainReplacesTheAnswerAndItsAge() = runTest {
        val cache = cache()
        cache.store("k", null)
        now += 5 * DAY_MS
        cache.store("k", "2")

        assertEquals(CachedLookup("2"), cache.find("k", 0))
    }

    @Test
    fun anAnswerFromTheFutureCountsAsOld() = runTest {
        val cache = cache()
        cache.store("k", "1")
        now -= DAY_MS

        assertNull(cache.find("k", 30 * DAY_MS))
    }

    @Test
    fun theFirstStoreOfARunDropsAnswersPastTheirLongestUse() = runTest {
        cache().store("old", "1")
        now += 10 * DAY_MS
        cache().store("recent", "2")
        now += 25 * DAY_MS
        cache().store("new", "3")

        assertNull(cache().find("old", Long.MAX_VALUE))
        assertEquals(CachedLookup("2"), cache().find("recent", Long.MAX_VALUE))
    }
}
