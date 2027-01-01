package com.universalmusic.player.app.car

import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.data.playlist.PersistedPlaylistEntry
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.screens.fileTrack
import com.universalmusic.player.ui.screens.libraryFolderTree
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CarCatalogTest {
    @Test
    fun rootAndUnknownRequestsDoNotStartThePlayer() = runTest {
        val library = PlayerCarLibrary { error("Opened the player") }
        val sections = library.children(ROOT)!!
        assertEquals(listOf("Offline favorites", "Downloads", "Local folders", "Kainos playlists"), sections.map { it.title })
        assertTrue(sections.none { it.playable })
        assertNull(library.children("file:///private"))
        assertFalse(library.selectPaused("https://example.org/song"))
    }

    @Test
    fun aRepeatedPlaylistEntryIsSelectedByIdentityAfterReorderAndRejectedAfterRemoval() {
        val song = fileTrack("/music/Song.flac").toPersisted(0)
        val first = PersistedPlaylistEntry("a", song)
        val second = PersistedPlaylistEntry("b", song)
        fun browse(request: String, vararg entries: PersistedPlaylistEntry) = CarCatalog().apply {
            playlists(listOf(PersistedKainosPlaylist("playlist", "My list", entries.toList())), request)
        }
        val parent = browse(PLAYLISTS, first, second).children(PLAYLISTS)!!.single().id
        val catalog = browse(parent, first, second)
        val id = catalog.children(parent)!!.last().id
        assertEquals(1, catalog.selection(id)?.index)
        assertEquals(0, browse(id, second, first).selection(id)?.index)
        assertNull(browse(id, first).selection(id))
        assertNull(browse(id, first, second.copy(track = fileTrack("/music/Other.flac").toPersisted(0))).selection(id))
    }

    @Test
    fun offlinePagesKeepTheFullQueueAndNeverOfferNetworkFallback() {
        val stream = PlaybackSource(
            ProviderId.SPOTIFY, "song", isPlayable = true,
            handle = PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "song"),
        )
        val files = (1..180).map { fileTrack("/music/$it.flac") }
        val mixed = files.map { it.copy(sources = it.sources + stream) }
        val catalog = CarCatalog()
        catalog.offline(FAVORITES, mixed + files.first().copy(canonicalId = "stream", sources = listOf(stream)))
        val pages = catalog.children(FAVORITES)!!
        assertTrue(pages.size > 1 && pages.none { it.playable })
        val rows = pages.flatMap { catalog.children(it.id)!! }
        assertEquals(files.map { it.title }, rows.map { it.title })
        val last = catalog.selection(rows.last().id)!!
        assertEquals(files, last.tracks)
        assertEquals(files.lastIndex, last.index)
    }

    @Test
    fun voiceMatchesAnOfflineSongWithoutGuessingOtherVersions() {
        val song = fileTrack("/music/Spring.flac").copy(artists = listOf(ArtistRef("a", "Léa")))
        val tracks = listOf(song.copy(title = "Spring (Live)"), song, song.copy(sources = emptyList()))
        assertEquals(listOf(song), voiceSelection("spring by Léa", tracks)?.tracks)
        val copies = listOf(song.copy(canonicalId = "yt:cached"), song)
        assertEquals(listOf(song), voiceSelection("Spring", copies)?.tracks)
        assertEquals(copies, voiceSelection("Spring", copies, hideDuplicates = false)?.tracks)
        assertNull(voiceSelection("ring", tracks))
        assertNull(voiceSelection("", tracks))
    }

    @Test
    fun foldersReuseLibraryOrderingWithoutExposingPathsOrAcceptingRemovedTracks() {
        val files = listOf(fileTrack("/private/Album/10.flac"), fileTrack("/private/Album/2.flac"))
        fun browse(request: String, size: Int = 2) = CarCatalog().apply {
            folders(libraryFolderTree(listOf("/private"), files.take(size)), request)
        }
        val root = browse(FOLDERS).children(FOLDERS)!!.single().id
        val album = browse(root).children(root)!!.single()
        val rows = browse(album.id).children(album.id)!!
        assertEquals(listOf("2", "10"), rows.map { it.title })
        val id = rows.first().id
        assertFalse(id.contains("private"))
        assertEquals(files.reversed(), browse(id).selection(id)?.tracks)
        assertNull(browse(id, 1).selection(id))
    }
}
