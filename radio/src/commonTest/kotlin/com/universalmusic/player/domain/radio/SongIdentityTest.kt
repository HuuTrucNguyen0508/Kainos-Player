package com.universalmusic.player.domain.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SongIdentityTest {
    @Test
    fun anArtistlessFileIsReadAsArtistAndTitleOnlyInThatShape() {
        val shaped = song("local:1", "Seed Artist - Seed Song", artist = null)
        assertEquals(seedSong.identify().key, shaped.identify().key)
        assertNull(song("local:2", "Seed Song", artist = null).identify().facts)
        assertNull(song("local:3", "Nightcore - Seed Song", artist = null).identify().facts)
    }

    @Test
    fun namelessSongsAreOnlyEqualToThemselves() {
        assertNotEquals(song("local:1", "Track 1", null).identify().key, song("local:2", "Track 1", null).identify().key)
    }

    @Test
    fun versionsOfOneSongAreOneFamily() {
        val plain = song("a", "Halo", "Star").identify().families
        for (title in listOf("Halo (Live)", "Halo - Acoustic Version", "Halo (Someone Remix)", "Halo (Sped Up)")) {
            assertTrue(song("b", title, "Star").identify().families.any(plain::contains), title)
        }
    }

    @Test
    fun differentSongsAreDifferentFamilies() {
        fun apart(a: String, b: String) =
            assertTrue(song("a", a, "Star").identify().families.none(song("b", b, "Star").identify().families::contains), "$a / $b")
        apart("Game - Opening", "Game - Ending")
        apart("Nightcore - One", "Nightcore - Two")
    }

    @Test
    fun aSongCreditedToEitherArtistFirstIsOneFamily() {
        val one = suggested("Legends", "Band & Singer").identify()!!
        val other = suggested("Legends", "Singer").identify()!!
        assertTrue(one.families.any(other.families::contains))
    }
}
