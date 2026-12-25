package com.universalmusic.player.domain.radio

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StationDrawTest {
    private fun pooled(title: String, artist: String, score: Double = 1.0, known: Boolean = false, resting: Boolean = false): PoolSong {
        val candidate = suggested(title, artist)
        return PoolSong(StationSong(candidate, candidate.identify()!!, mapOf(RadioPath(RadioLane.YOUTUBE, "s") to score), emptyList()), known, resting)
    }

    private fun draw(pool: List<PoolSong>, dials: RadioDials = RadioDials(), tail: List<String?> = emptyList(), seed: Int = 1, chance: (String) -> Double = { 1.0 }) =
        StationDraw(pool, dials, Random(seed), chance, tail, emptyList())

    private fun StationDraw.take(count: Int) = List(count) { next()?.also(::accept) }.filterNotNull()

    @Test
    fun noArtistComesTwiceWithinFourSongs() {
        val pool = ('a'..'e').flatMap { artist -> (1..6).map { pooled("$artist $it", "artist $artist", score = if (artist == 'a') 50.0 else 1.0) } }
        repeat(20) { seed ->
            val drawn = draw(pool, tail = listOf("artist a", "artist b"), seed = seed).take(16).map { it.song.identity.lead }
            (listOf("artist a", "artist b") + drawn).windowed(4).forEach { assertEquals(4, it.toSet().size, "$drawn") }
        }
    }

    @Test
    fun oneArtistOnlyStillPlaysRatherThanEndingTheStation() {
        val drawn = draw(listOf(pooled("One", "same"), pooled("Two", "same")), tail = listOf("same")).take(3)
        assertEquals(1, drawn.size)
    }

    @Test
    fun aRestingSongWaitsWhileAnythingElseIsLeft() {
        repeat(20) { seed ->
            val pool = listOf(pooled("Rest", "a", score = 100.0, resting = true), pooled("Fresh", "b", score = 0.1))
            assertEquals(listOf("Fresh"), draw(pool, seed = seed).take(2).map { it.song.candidate.title })
        }
    }

    @Test
    fun mixedKeepsFortyPercentKnown() {
        val pool = (1..60).map { pooled("k $it", "ka $it", known = true) } + (1..60).map { pooled("u $it", "ua $it", score = 5.0) }
        assertEquals(20, draw(pool).take(50).count { it.known })
    }

    @Test
    fun aSideThatRunsOutLendsItsPlaceOnlyInMixed() {
        val known = (1..5).map { pooled("k $it", "ka $it", known = true) }
        val unknown = (1..5).map { pooled("u $it", "ua $it") }
        assertEquals(5, draw(known).take(5).size)
        assertEquals(5, draw(unknown).take(5).size)
        assertNull(draw(unknown, RadioDials(RadioFamiliarity.MINE)).next())
        assertNull(draw(known, RadioDials(RadioFamiliarity.NEW)).next())
    }

    @Test
    fun closeSticksToTheBestSuggestionsMoreThanFar() {
        val pool = (1..40).map { pooled("s $it", "a $it", score = 1.0 / (20 + it)) }
        fun meanRank(distance: RadioDistance) = (0 until 300).map { seed ->
            draw(pool, RadioDials(RadioFamiliarity.NEW, distance), seed = seed).next()!!.song.candidate.title.substringAfter(' ').toInt()
        }.average()
        assertTrue(meanRank(RadioDistance.CLOSE) < meanRank(RadioDistance.BALANCED))
        assertTrue(meanRank(RadioDistance.BALANCED) < meanRank(RadioDistance.FAR))
    }

    @Test
    fun aQuietArtistIsRarerButNotGone() {
        val pool = listOf(pooled("A", "a"), pooled("B", "b"))
        val first = (0 until 1000).count { draw(pool, seed = it, chance = { artist -> if (artist == "a") 0.5 else 1.0 }).next()!!.song.candidate.title == "A" }
        assertTrue(first in 280..390, "drawn $first times of 1000")
    }
}
