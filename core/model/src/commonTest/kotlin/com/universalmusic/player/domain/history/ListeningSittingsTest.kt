package com.universalmusic.player.domain.history

import com.universalmusic.player.data.history.Listen
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals

private const val MINUTE = 60_000L

class ListeningSittingsTest {
    private val songs = "abcdef".map { Track("local:$it", "Song $it", listOf(ArtistRef("artist:$it", "Artist $it"))) }

    private fun listen(song: Char, startMinute: Long, minutes: Long = 3, completed: Boolean = true) =
        Listen("local:$song", startMinute * MINUTE, minutes * MINUTE, completed)

    private fun sittings(vararg listens: Listen, limit: Int = 60) =
        listeningSittings(ListenLog(listens.toList(), songs), limit)

    private fun ListeningSitting.letters() = tracks.joinToString("") { it.title.takeLast(1) }

    @Test
    fun aGapLongerThanHalfAnHourAfterTheLastSongStartsANewSitting() {
        val found = sittings(
            listen('a', 0), listen('b', 3), listen('c', 36), // exactly 30 minutes after b ended
            listen('d', 70), listen('e', 73), listen('f', 76), // 31 minutes after c ended
        )
        assertEquals(listOf("def", "abc"), found.map { it.letters() })
        assertEquals(70 * MINUTE to 79 * MINUTE, found.first().startedAtMs to found.first().endedAtMs)
        assertEquals(9 * MINUTE, found.first().listenedMs)
    }

    @Test
    fun aLongSongIsNotSilence() {
        assertEquals(listOf("abc"), sittings(listen('a', 0, minutes = 50), listen('b', 60), listen('c', 63)).map { it.letters() })
    }

    @Test
    fun quickSkipsAreLeftOutAndDoNotMakeASitting() {
        val skipped = Listen("local:c", 6 * MINUTE, 20_000, completed = false)
        assertEquals(emptyList(), sittings(listen('a', 0), listen('b', 3), skipped))
        assertEquals(listOf("abd"), sittings(listen('a', 0), listen('b', 3), skipped, listen('d', 7)).map { it.letters() })
    }

    @Test
    fun aSongOnRepeatShowsOnceButItsTimeCounts() {
        val sitting = sittings(listen('a', 0), listen('a', 3), listen('b', 6), listen('a', 9), listen('c', 12)).single()
        assertEquals("abac", sitting.letters())
        assertEquals(15 * MINUTE, sitting.listenedMs)
        assertEquals("Artist a", sitting.topArtists.first())
        assertEquals(emptyList(), sittings(listen('a', 0), listen('b', 3), listen('a', 6)), "two songs are not a sitting")
    }

    @Test
    fun songsWithoutMetadataAreLeftOut() {
        val log = ListenLog(listOf(listen('a', 0), listen('z', 3), listen('b', 6)), songs)
        assertEquals(emptyList(), listeningSittings(log))
    }

    @Test
    fun theNewestSittingsComeFirstUpToTheLimitWithIdsThatDoNotMove() {
        val evening = arrayOf(listen('a', 0), listen('b', 3), listen('c', 6))
        val morning = arrayOf(listen('d', 600), listen('e', 603), listen('f', 606))
        val both = sittings(*evening, *morning)
        assertEquals(listOf("def"), sittings(*evening, *morning, limit = 1).map { it.letters() })
        val grown = sittings(*evening, *morning, listen('a', 609))
        assertEquals(both.map { it.id }, grown.map { it.id })
        assertEquals("defa", grown.first().letters())
        assertEquals(emptyList(), sittings())
    }

    @Test
    fun atMostThreeArtistsAreNamedByTimeHeard() {
        val sitting = sittings(listen('a', 0, 2), listen('b', 2, 5), listen('c', 7, 4), listen('d', 11, 3)).single()
        assertEquals(listOf("Artist b", "Artist c", "Artist d"), sitting.topArtists)
    }
}
