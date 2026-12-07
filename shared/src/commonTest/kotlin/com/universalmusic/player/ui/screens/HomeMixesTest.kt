package com.universalmusic.player.ui.screens

import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.mix.MixBond
import com.universalmusic.player.domain.mix.MixIdentity
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.components.SourceKind
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeMixesTest {
    @Test
    fun aCircleIsNamedForItsLeadAndListsTheOthers() {
        val two = MixIdentity.Circle(listOf("Ada", "Bram", "Cleo"), MixBond.PLAYED_TOGETHER)
        assertEquals("Ada mix", mixTitle(two))
        assertEquals("With Bram and Cleo", mixArtistLine(two))
        assertEquals("With Bram, Cleo, Dex and more", mixArtistLine(MixIdentity.Circle(listOf("Ada", "Bram", "Cleo", "Dex", "Eli"), MixBond.LIKED_TOGETHER)))
    }

    @Test
    fun genreAndFavoritesMixesNameTheirFirstArtists() {
        val genre = MixIdentity.Genre("ambient", listOf("Mara", "Noor", "Otto", "Pia"))
        assertEquals("Ambient mix", mixTitle(genre))
        assertEquals("Tagged ambient in your files", mixReason(genre))
        assertEquals("Mara, Noor, Otto and more", mixArtistLine(genre))
        assertEquals("Favorites mix", mixTitle(MixIdentity.Favorites(listOf("A", "B", "C"))))
    }

    @Test
    fun sourcesCountInLibraryOrderAndMetaCountsRarelyPlayed() {
        val tracks = listOf(ProviderId.YOUTUBE_MUSIC, ProviderId.SPOTIFY, ProviderId.LOCAL, ProviderId.SPOTIFY)
            .mapIndexed { i, provider -> track("t$i", "A$i", provider = provider) }
        val mix = SmartMix("m", MixIdentity.Favorites(listOf("A0")), tracks, freshCount = 3, day = 0)
        assertEquals(listOf(SourceKind.Local to 1, SourceKind.Spotify to 2, SourceKind.YouTube to 1), mixSources(mix))
        assertEquals("4 songs · 3 rarely played", mixMeta(mix))
        assertEquals("4 songs", mixMeta(mix.copy(freshCount = 0)))
    }

    private fun song(artist: String, n: Int, art: String? = null) =
        track("$artist $n", artist, provider = ProviderId.LOCAL, canonicalId = "local:$artist-$n").copy(artwork = art?.let(::Artwork))

    @Test
    fun theCoverShowsFourArtistsBeforeASecondSongByAny() {
        val tracks = listOf(
            song("Ada", 0, "ada.jpg"), song("Ada", 1, "ada2.jpg"), song("Bram", 0), song("Cleo", 0, "shared.jpg"),
            song("Dex", 0, "shared.jpg"), song("Eli", 0, "eli.jpg"),
        )
        val mix = SmartMix("m", MixIdentity.Favorites(listOf("Ada")), tracks, freshCount = 0, day = 0)

        // Bram has no art and gets a placeholder; Dex's cover repeats Cleo's, so Eli takes the fourth square.
        assertEquals(
            listOf(MixTile(Artwork("ada.jpg"), "Ada"), MixTile(null, "Bram"), MixTile(Artwork("shared.jpg"), "Cleo"), MixTile(Artwork("eli.jpg"), "Eli")),
            mixCoverTiles(mix),
        )
    }

    @Test
    fun theCoverTreatsAYouTubeChannelAndItsArtistAsOneArtist() {
        val tracks = listOf(song("Ada", 0), song("Ada - Topic", 0), song("Bram", 0), song("Cleo", 0), song("Dex", 0))
        val mix = SmartMix("m", MixIdentity.Favorites(listOf("Ada")), tracks, freshCount = 0, day = 0)

        assertEquals(listOf("Ada", "Bram", "Cleo", "Dex"), mixCoverTiles(mix).map { it.seed })
    }

    @Test
    fun threeArtistsFillTheFourthSquareWithAnotherSong() {
        val tracks = listOf(song("Ada", 0), song("Bram", 0), song("Cleo", 0), song("Ada", 1, "ada.jpg"), song("Bram", 1))
        val mix = SmartMix("m", MixIdentity.Favorites(listOf("Ada")), tracks, freshCount = 0, day = 0)

        assertEquals(listOf("Ada", "Bram", "Cleo", "Ada 1"), mixCoverTiles(mix).map { it.seed })
        assertEquals(Artwork("ada.jpg"), mixCoverTiles(mix).last().artwork)
    }

    @Test
    fun mixRowsNeverEndInAnEmptySlot() {
        assertEquals(listOf(1, 1, 1), smartMixRows(mixCount = 3, shelfColumns = 1))
        assertEquals(listOf(3), smartMixRows(mixCount = 3, shelfColumns = 3))
        assertEquals(listOf(1, 2), smartMixRows(mixCount = 3, shelfColumns = 2))
        assertEquals(listOf(2, 2), smartMixRows(mixCount = 4, shelfColumns = 3))
        assertEquals(listOf(2), smartMixRows(mixCount = 2, shelfColumns = 2))
        assertEquals(listOf(1), smartMixRows(mixCount = 1, shelfColumns = 3))
        assertEquals(emptyList(), smartMixRows(mixCount = 0, shelfColumns = 2))
    }
}
