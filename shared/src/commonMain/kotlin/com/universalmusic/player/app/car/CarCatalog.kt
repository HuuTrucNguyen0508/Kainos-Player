package com.universalmusic.player.app.car

import com.universalmusic.player.data.cache.offlineOnly
import com.universalmusic.player.data.library.toDomain
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.CarItem
import com.universalmusic.player.platform.sha256Bytes
import com.universalmusic.player.ui.screens.LibraryFolder

internal const val ROOT = "kainos:root"
internal const val FAVORITES = "favorites"
internal const val DOWNLOADS = "downloads"
internal const val FOLDERS = "folders"
internal const val PLAYLISTS = "playlists"

private fun folder(id: String, title: String, subtitle: String? = null) =
    CarItem(id, title, subtitle, playable = false)

internal val carSections = listOf(
    folder(FAVORITES, "Offline favorites"),
    folder(DOWNLOADS, "Downloads"),
    folder(FOLDERS, "Local folders"),
    folder(PLAYLISTS, "Kainos playlists", "May stream"),
)

internal data class CarSelection(val tracks: List<Track>, val index: Int)

// Media IDs leave the process. A local canonical ID or folder ID can contain a private SAF URI.
private fun opaque(key: String) = sha256Bytes(key.encodeToByteArray()).toHexString(0, 16)

internal class CarCatalog {
    private val rows = mutableMapOf<String, List<CarItem>>(ROOT to carSections)
    private val items = carSections.associateByTo(mutableMapOf()) { it.id }
    private val selections = mutableMapOf<String, CarSelection>()

    fun children(id: String): List<CarItem>? = rows[id]
    fun item(id: String): CarItem? = items[id]
    fun selection(id: String): CarSelection? = selections[id]

    fun offline(parent: String, tracks: List<Track>) {
        publish(parent, songs(parent, tracks.mapNotNull(Track::offlineOnly)))
    }

    fun playlists(playlists: List<PersistedKainosPlaylist>, requested: String) {
        publish(PLAYLISTS, playlists.map { playlist ->
            val id = "$PLAYLISTS/${opaque(playlist.id)}"
            if (requested.startsWith(id)) {
                val entries = playlist.entries.mapNotNull { entry ->
                    val track = entry.track.toDomain()
                    if (track.sources.any { it.isPlayable }) entry.entryId to track else null
                }
                publish(id, songs(id, entries.map { it.second }) { entries[it].first })
            }
            folder(id, playlist.title, "May stream")
        })
    }

    fun folders(roots: List<LibraryFolder>, requested: String) {
        fun visit(parent: String, folders: List<LibraryFolder>, tracks: List<Track>) {
            val children = folders.map { child ->
                val id = "$FOLDERS/${opaque(child.id)}"
                visit(id, child.folders, child.tracks)
                folder(id, child.name)
            }
            if (requested.substringBefore('@').substringBefore('#') == parent) {
                publish(parent, children + songs(parent, tracks.mapNotNull(Track::offlineOnly)))
            } else {
                for (child in children) items[child.id] = child
            }
        }
        visit(FOLDERS, roots, emptyList())
    }

    private fun songs(parent: String, tracks: List<Track>, entryId: (Int) -> String = { "" }): List<CarItem> =
        tracks.mapIndexed { index, track ->
            val id = "$parent@${opaque(entryId(index) + "/" + track.canonicalId)}"
            selections[id] = CarSelection(tracks, index)
            CarItem(id, track.title, track.artistLine.ifBlank { null }, playable = true)
        }

    // Legacy browsers can truncate a long unpaged result.
    private fun publish(parent: String, children: List<CarItem>) {
        for (child in children) items[child.id] = child
        if (children.size <= PAGE_SIZE) {
            rows[parent] = children
            return
        }
        rows[parent] = children.chunked(PAGE_SIZE).mapIndexed { index, page ->
            val id = "$parent#$index"
            rows[id] = page
            val start = index * PAGE_SIZE
            folder(id, "${start + 1}–${start + page.size}", page.first().title).also { items[id] = it }
        }
    }

    private companion object {
        const val PAGE_SIZE = 80
    }
}

internal fun voiceSelection(query: String, tracks: List<Track>, hideDuplicates: Boolean = true): CarSelection? {
    val wanted = TrackNormalizer.fold(query)
    if (wanted.isBlank()) return null
    val matches = tracks.filter { track ->
        val title = TrackNormalizer.fold(track.title)
        val artist = TrackNormalizer.fold(track.artistLine)
        wanted == title || wanted == "$title by $artist" || wanted == "$title $artist" || wanted == artist
    }.mapNotNull(Track::offlineOnly)
    if (matches.isEmpty()) return null
    val queue = if (hideDuplicates) DuplicateTracks.group(matches).visible(matches) else matches
    return CarSelection(queue, 0)
}
