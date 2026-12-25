package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.model.AlbumRef
import com.universalmusic.player.domain.model.ArtistRef
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnMusicSourcesTest {
    private fun ids(candidates: List<RadioCandidate>) = candidates.map { it.track!!.canonicalId }

    @Test
    fun soundRanksFilesByHowTheyMeasure() = runTest {
        val files = (0..4).map { song("local:$it", "File $it", "Artist $it") }
        val features = files.associate { it.canonicalId to sound(it.canonicalId.substringAfter(':').toDouble()) }
        val source = SoundSource { libraryOf(files, features = features) }
        assertEquals(listOf("local:1", "local:2", "local:3", "local:4"), ids(source.similarTo(files[0])))
        assertEquals(emptyList(), source.similarTo(seedSong), "nothing measured the seed")
    }

    @Test
    fun aStreamedSeedSoundsLikeTheListenersFileOfIt() = runTest {
        val files = listOf(song("local:seed", "Seed Song", "Seed Artist"), song("local:near", "Near", "A"), song("local:far", "Far", "B"))
        val features = mapOf("local:seed" to sound(0.0), "local:near" to sound(0.2), "local:far" to sound(3.0))
        assertEquals(listOf("local:near", "local:far"), ids(SoundSource { libraryOf(files, features = features) }.similarTo(seedSong)))
    }

    @Test
    fun halfAndDoubleTempoAreCloseAndAnUnsureTempoIsIgnored() {
        val files = listOf(80.0, 100.0, 120.0, 140.0, 160.0).mapIndexed { index, bpm -> song("local:$index", "F $index", "A") to sound(0.0, bpm) }
        val space = SoundSpace.of(libraryOf(files.map { it.first }, features = files.associate { it.first.canonicalId to it.second }))
        val seed = sound(0.0, 70.0)
        assertTrue(space.distance(seed, sound(0.0, 140.0)) < space.distance(seed, sound(0.0, 100.0)))
        assertEquals(0.0, space.distance(seed, sound(0.0, 100.0, confidence = 0.0)), 1e-9)
        assertEquals(0.0, space.distance(seed, sound(0.0, bpm = null)), 1e-9)
    }

    @Test
    fun theLibraryLinksPeopleBeforeGenreAndLeavesStrangersOut() = runTest {
        val library = libraryOf(
            local = listOf(
                song("local:genre", "Same Genre", "Stranger", genre = "City Pop"),
                song("local:other", "Nothing Shared", "Nobody", genre = "Metal"),
                song("local:guest", "Duet (feat. Seed Artist)", "Friend"),
                song("local:lead", "Another One", "Seed Artist", genre = "City Pop"),
                song("local:seed", "Seed Song", "Seed Artist", genre = "City Pop"),
            ),
            known = listOf(song("spotify:lead", "Liked One", "Seed Artist")),
        )
        val found = ids(LibrarySource { library }.similarTo(seedSong))
        assertEquals(setOf("local:lead", "spotify:lead"), found.take(2).toSet())
        assertEquals(listOf("local:guest", "local:genre"), found.drop(2))
        assertFalse("local:other" in found || "local:seed" in found)
    }

    @Test
    fun aNightcoreFileNobodyIsCreditedForLeadsToTheOthers() = runTest {
        val library = libraryOf(listOf(
            song("local:plain", "Angel With A Shotgun", null),
            song("local:nightcore", "Nightcore - Angel With A Shotgun", null),
            song("local:sped", "Rockefeller Street (Sped Up)", null),
        ))
        assertEquals(setOf("local:nightcore", "local:sped"), ids(LibrarySource { library }.similarTo(song("local:x", "Nightcore Dirty Thoughts", null))).toSet())
        assertEquals(emptyList(), LibrarySource { library }.similarTo(song("local:y", "Dirty Thoughts", null)))
    }

    @Test
    fun artistsTheServicesNamedLinkSongsTheLibraryAloneCouldNot() {
        val library = libraryOf(listOf(song("local:1", "One", "Neighbour"), song("local:2", "Two", "Closer Neighbour"), song("local:3", "Three", "Nobody")))
        val music = OwnMusic(library, SongIdentities())
        val source = LibrarySource { library }
        assertEquals(emptyList(), source.similarTo(seedSong, music))
        assertEquals(listOf("local:2", "local:1"), ids(source.similarTo(seedSong, music, listOf("closer neighbour", "neighbour"))))
    }

    @Test
    fun oneAlbumArtistLinksTheSongsOfASoundtrack() = runTest {
        fun onAlbum(id: String, title: String, artist: String, albumArtist: String) =
            song(id, title, artist).copy(album = AlbumRef("album:$albumArtist", albumArtist, artists = listOf(ArtistRef("x", albumArtist))))
        val seed = onAlbum("local:seed", "Opening", "Singer A", "Studio")
        val library = libraryOf(listOf(seed, onAlbum("local:same", "Ending", "Singer B", "Studio"), onAlbum("local:else", "Other", "Singer C", "Label")))
        assertEquals(listOf("local:same"), ids(LibrarySource { library }.similarTo(seed)))
    }

    @Test
    fun aBroadGenreOnlyCompletesAShortList() = runTest {
        val pop = (1..100).map { song("local:pop$it", "Pop $it", "Artist $it", genre = "Pop") } + song("local:rock", "Rock", "Rocker", genre = "Rock")
        val seed = song("local:seed", "Seed", "Seed Artist", genre = "Pop")
        assertEquals(20, LibrarySource { libraryOf(pop + seed) }.similarTo(seed).size)
    }

    @Test
    fun soundSettlesEqualLinks() = runTest {
        val files = (1..3).map { song("local:$it", "File $it", "Seed Artist") }
        val features = mapOf("spotify:seed" to sound(0.0), "local:1" to sound(2.0), "local:2" to sound(1.0), "local:3" to sound(0.1))
        assertEquals(listOf("local:3", "local:2", "local:1"), ids(LibrarySource { libraryOf(files, features = features) }.similarTo(seedSong)))
    }
}
