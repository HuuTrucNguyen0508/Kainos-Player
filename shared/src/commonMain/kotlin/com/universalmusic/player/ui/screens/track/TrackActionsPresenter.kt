package com.universalmusic.player.ui.screens

import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.playlist.PersistedKainosPlaylist
import com.universalmusic.player.domain.matching.DuplicateGroups
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.PlayerSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A short confirmation after a row action; [id] lets the notice bar time out the right one. */
internal data class TrackActionNotice(val id: Long, val message: String)

/**
 * The actions behind a track row's menu. Hearts go through the same library call Now Playing
 * uses, so account-scoped Spotify hearts, heart downloads and Home sync heart ops all follow.
 */
internal class TrackActionsPresenter(
    val favorites: StateFlow<Set<String>>,
    val playlists: StateFlow<List<PersistedKainosPlaylist>>,
    private val playNextAction: (Track) -> Unit,
    private val addToQueueAction: (Track) -> Unit,
    private val toggleFavoriteTrack: (Track) -> Boolean,
    private val syncNowPlayingFavorite: (canonicalId: String, favorite: Boolean) -> Unit,
    private val addTracksToPlaylist: (String, List<Track>) -> PersistedKainosPlaylist?,
    private val createPlaylistWith: (String, List<Track>) -> PersistedKainosPlaylist,
    /** Opens an album or artist page; null where no page can open (the menu then hides Go to). */
    private val openCollection: ((CollectionRef) -> Unit)? = null,
    /** Starts a station from one or more songs; null hides Start radio. */
    private val startStationAction: ((List<Track>, String?) -> Boolean)? = null,
    /** Copies Hide duplicates leaves out: a heart on any copy shows on, and is removed from, the one listed. */
    private val duplicates: StateFlow<DuplicateGroups> = MutableStateFlow(DuplicateGroups.NONE),
    private val unheartTrackIds: (Set<String>) -> Unit = {},
) {
    private var nextNoticeId = 0L
    private val _notice = MutableStateFlow<TrackActionNotice?>(null)
    val notice: StateFlow<TrackActionNotice?> = _notice.asStateFlow()

    /** Rows that cannot play in-app would only be skipped by the queue. */
    fun canQueue(track: Track): Boolean = track.sources.any { it.isPlayable }

    fun playNext(track: Track) {
        if (!canQueue(track)) return
        playNextAction(track)
        announce("Playing next: ${track.title}")
    }

    fun addToQueue(track: Track) {
        if (!canQueue(track)) return
        addToQueueAction(track)
        announce("Added to queue: ${track.title}")
    }

    /** Hearted directly, or through a copy Hide duplicates leaves out. */
    fun isFavorite(track: Track, favorites: Set<String>): Boolean =
        track.canonicalId in duplicates.value.effectiveFavorites(favorites)

    fun toggleFavorite(track: Track) {
        val copies = duplicates.value.copiesOf(track.canonicalId) - track.canonicalId
        val heartedCopies = copies.filterTo(mutableSetOf()) { it in favorites.value }
        if (heartedCopies.isNotEmpty()) {
            // Remove heart means the song: otherwise a hidden copy would keep the row hearted.
            unheartTrackIds(heartedCopies)
            if (track.canonicalId in favorites.value) toggleFavoriteTrack(track)
            syncNowPlayingFavorite(track.canonicalId, false)
            heartedCopies.forEach { syncNowPlayingFavorite(it, false) }
            announce("Removed heart from ${track.title}")
            return
        }
        val favorite = toggleFavoriteTrack(track)
        // Only moves the Now Playing heart when this row is the current track.
        syncNowPlayingFavorite(track.canonicalId, favorite)
        announce(if (favorite) "Hearted ${track.title}" else "Removed heart from ${track.title}")
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val before = playlists.value.firstOrNull { it.id == playlistId } ?: return
        if (before.entries.any { it.track.canonicalId == track.canonicalId }) {
            announce("Already in ${before.title}")
            return
        }
        val after = addTracksToPlaylist(playlistId, listOf(track)) ?: return
        announce("Added to ${after.title}")
    }

    fun createPlaylist(name: String, track: Track) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val created = createPlaylistWith(trimmed, listOf(track))
        announce("Added to ${created.title}")
    }

    /** The album page Go to album opens, or null to hide it. */
    fun albumPage(track: Track): CollectionRef? = if (openCollection == null) null else track.albumPage()

    /** One page per credited artist; empty hides Go to artist. */
    fun artistPages(track: Track): List<CollectionRef> = if (openCollection == null) emptyList() else track.artistPages()

    fun goTo(ref: CollectionRef) {
        openCollection?.invoke(ref)
    }

    fun canStartRadio(track: Track): Boolean = startStationAction != null && canQueue(track)

    fun startRadio(track: Track) = startRadio(listOf(track), null)

    fun startRadio(tracks: List<Track>, title: String?) {
        val start = startStationAction ?: return
        val seeds = stationSeeds(tracks)
        if (seeds.isEmpty() || !start(seeds, title)) {
            announce("Couldn’t start radio")
            return
        }
        announce("Radio from ${title ?: seeds.first().title}")
    }

    /** The station of [title] ended before its first song. */
    fun stationFoundNothing(title: String) = announce("Found no songs like $title")

    fun saveSitting(title: String, tracks: List<Track>) {
        val saved = createPlaylistWith(title, tracks)
        announce("Saved “${saved.title}”")
    }

    fun loadedSitting() = announce("Loaded into Queue · Paused")

    fun dismissNotice(id: Long) {
        _notice.update { if (it?.id == id) null else it }
    }

    private fun announce(message: String) {
        _notice.value = TrackActionNotice(++nextNoticeId, message)
    }

    companion object {
        fun from(
            container: AppContainer,
            openCollection: ((CollectionRef) -> Unit)? = null,
            startStation: ((List<Track>, String?) -> Boolean)? = null,
        ): TrackActionsPresenter =
            from(
                container.library, container.player, container.kainosPlaylists, openCollection, startStation,
                container.duplicateGroups, container::catalogTrack,
            )

        fun from(
            library: LibraryRepository,
            player: PlayerSession,
            playlists: KainosPlaylistRepository,
            openCollection: ((CollectionRef) -> Unit)? = null,
            startStation: ((List<Track>, String?) -> Boolean)? = null,
            duplicates: StateFlow<DuplicateGroups> = MutableStateFlow(DuplicateGroups.NONE),
            /** Listed copies by id, so a hidden copy's heart can be removed with its own track. */
            catalogTrack: (String) -> Track? = { id -> library.savedTracks.value.firstOrNull { it.canonicalId == id } },
        ): TrackActionsPresenter = TrackActionsPresenter(
            favorites = library.favoriteIds,
            playlists = playlists.playlists,
            playNextAction = player::playNext,
            addToQueueAction = player::addToQueue,
            toggleFavoriteTrack = library::toggleFavorite,
            syncNowPlayingFavorite = player::syncFavorite,
            addTracksToPlaylist = { id, tracks -> playlists.addTracks(id, tracks) },
            createPlaylistWith = { name, tracks -> playlists.create(name, tracks) },
            openCollection = openCollection,
            startStationAction = startStation,
            duplicates = duplicates,
            unheartTrackIds = { ids ->
                ids.forEach { id ->
                    val copy = catalogTrack(id) ?: return@forEach
                    if (id in library.favoriteIds.value) library.toggleFavorite(copy)
                }
            },
        )
    }
}
