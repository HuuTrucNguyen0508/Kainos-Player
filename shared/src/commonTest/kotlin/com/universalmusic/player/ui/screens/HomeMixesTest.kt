package com.universalmusic.player.ui.screens

import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.mix.MixBond
import com.universalmusic.player.domain.mix.MixIdentity
import com.universalmusic.player.domain.mix.SmartMix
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
        val mix = SmartMix("m", MixIdentity.Favorites(listOf("A0")), tracks, freshCount = 3)
        assertEquals(listOf(SourceKind.Local to 1, SourceKind.Spotify to 2, SourceKind.YouTube to 1), mixSources(mix))
        assertEquals("4 songs · 3 rarely played", mixMeta(mix))
        assertEquals("4 songs", mixMeta(mix.copy(freshCount = 0)))
    }
}
