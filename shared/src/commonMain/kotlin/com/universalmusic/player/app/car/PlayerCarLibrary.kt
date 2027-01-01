package com.universalmusic.player.app.car

import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.cache.withHeartedAudioCache
import com.universalmusic.player.data.cache.withoutHeartedAudioCache
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.CarItem
import com.universalmusic.player.platform.CarLibrary
import com.universalmusic.player.ui.screens.libraryFolderTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class PlayerCarLibrary(private val container: () -> AppContainer) : CarLibrary {
    override suspend fun children(parentId: String): List<CarItem>? =
        if (parentId == ROOT) carSections else catalog(parentId)?.children(parentId)

    override suspend fun item(id: String): CarItem? =
        carSections.find { it.id == id } ?: catalog(id)?.item(id)

    override suspend fun selectPaused(id: String): Boolean = load(catalog(id)?.selection(id))

    override suspend fun selectSearchPaused(query: String): Boolean {
        if (query.isBlank()) return false
        val app = readyContainer()
        val selection = withContext(Dispatchers.IO) {
            voiceSelection(
                query, app.local.libraryTracks.value + app.downloadedTracks(),
                hideDuplicates = app.settings.value.libraryHideDuplicates,
            )
        }
        return load(selection)
    }

    private suspend fun load(selected: CarSelection?): Boolean {
        if (selected == null) return false
        withContext(Dispatchers.Main.immediate) {
            container().player.loadPaused(selected.tracks, selected.index)
        }
        return true
    }

    private suspend fun readyContainer(): AppContainer {
        val app = withContext(Dispatchers.Main.immediate) { container() }
        app.ready.first { it }
        return app
    }

    private suspend fun AppContainer.downloadedTracks(): List<Track> {
        val saved = (spotifyTracks.value + library.savedTracks.value).associateBy { it.canonicalId }
        return availableDownloads().sortedByDescending { it.downloadedAtMs }.mapNotNull { entry ->
            saved[entry.ownerCanonicalId]?.withHeartedAudioCache(entry)
        }
    }

    private suspend fun catalog(id: String): CarCatalog? {
        val section = id.substringBefore('/').substringBefore('@').substringBefore('#')
        if (carSections.none { it.id == section }) return null
        val app = readyContainer()
        return withContext(Dispatchers.IO) {
            CarCatalog().apply {
                when (section) {
                    FOLDERS -> folders(
                        libraryFolderTree(app.settings.value.localMusicFolders, app.local.libraryTracks.value),
                        id,
                    )
                    PLAYLISTS -> playlists(app.kainosPlaylists.playlists.value, id)
                    FAVORITES -> {
                        val cached = app.availableDownloads().associateBy { it.ownerCanonicalId }
                        offline(FAVORITES, app.resolveFavoriteTracks().map { track ->
                            cached[track.canonicalId]?.let(track::withHeartedAudioCache) ?: track.withoutHeartedAudioCache()
                        })
                    }
                    DOWNLOADS -> offline(DOWNLOADS, app.downloadedTracks())
                }
            }
        }
    }
}
