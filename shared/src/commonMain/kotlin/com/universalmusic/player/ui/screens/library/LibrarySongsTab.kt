package com.universalmusic.player.ui.screens

import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.stillwater
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.TrackSort
import com.universalmusic.player.ui.components.EmptyState
import com.universalmusic.player.ui.components.LocalTrackTable
import com.universalmusic.player.ui.components.TrackTableHeader
import com.universalmusic.player.ui.components.isNyx

@Composable
internal fun ColumnScope.LibrarySongsTab(
    state: LibraryUiState,
    listState: LazyListState,
    sortMenuOpen: Boolean,
    onSortMenuOpen: () -> Unit,
    onSortMenuDismiss: () -> Unit,
    onSortSelected: (TrackSort) -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onShuffleTracks: (List<Track>) -> Unit,
    trackActions: TrackActionsPresenter,
    onRefreshSpotify: () -> Unit,
    trackAvailability: (Track) -> TrackAvailabilityInfo,
    /** False when the count, Sort and Play all sit in Library's header instead of atop the list. */
    barInList: Boolean = true,
    /** Currently playing track id, when the skin marks the current song. */
    playingTrackId: String? = null,
) {
    val markPlaying = com.universalmusic.player.ui.theme.isTidelight() || isNyx() || LocalSkinTokens.current.skin.stillwater != null
    val songs = state.songs
    val queueSongs = state.queueSongs
    if (songs.isEmpty()) {
        EmptyState(
            if (state.needle.isEmpty()) {
                when {
                    state.favoritesOnly -> "No favorites yet"
                    state.readyOffline -> "Nothing plays offline yet"
                    else -> "No songs yet"
                }
            } else {
                "No songs match \"${state.query}\""
            },
            when {
                state.needle.isNotEmpty() -> "Try another title, artist, or album name."
                state.favoritesOnly -> "Heart songs from Now Playing or a song's menu. App favorites stay separate from Spotify Liked."
                state.localOnly -> "Scan your music folders from Settings, or turn off Local files only."
                state.readyOffline -> "Local files and downloaded hearts show up here. Heart a YouTube song to download it, or add music folders in Settings."
                else -> "Local files and Spotify likes show up here after a scan or Spotify refresh."
            },
        )
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            // Always present, so row indices stay put when the bar moves up into the header at wide widths.
            stickyHeader(key = "ledger") {
                LibraryLedgerSurface {
                    if (barInList) {
                        SongsLedgerBar(
                            state, sortMenuOpen, onSortMenuOpen, onSortMenuDismiss, onSortSelected,
                            onPlayTracks, onShuffleTracks, onRefreshSpotify,
                        )
                    }
                    LocalTrackTable.current?.let { TrackTableHeader(it, Modifier.padding(horizontal = 8.dp)) }
                }
            }
            items(songs, key = { it.canonicalId }) { track ->
                ActionTrackRow(
                    track = track,
                    actions = trackActions,
                    compact = true,
                    highlighted = markPlaying && playingTrackId != null && track.canonicalId == playingTrackId,
                    availability = remember(track, state.downloads) {
                        trackAvailability(track)
                    },
                    onClick = {
                        val index = queueSongs.indexOfFirst { it.canonicalId == track.canonicalId }
                            .coerceAtLeast(0)
                        onPlayTracks(queueSongs, index)
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                    trailing = {
                        LibraryTrackTrailing(
                            favorite = track.canonicalId in state.favorites,
                            track = track,
                        )
                    },
                )
            }
        }
    }
}

/** The Songs count, source tallies, Sort and Play all, wherever the layout puts them. */
@Composable
internal fun SongsLedgerBar(
    state: LibraryUiState,
    sortMenuOpen: Boolean,
    onSortMenuOpen: () -> Unit,
    onSortMenuDismiss: () -> Unit,
    onSortSelected: (TrackSort) -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onShuffleTracks: (List<Track>) -> Unit,
    onRefreshSpotify: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val queueSongs = state.queueSongs
    LibraryLedgerBar(
        countLine = songsCountLine(
            visible = state.songs.size,
            total = queueSongs.size,
            queryActive = state.needle.isNotEmpty(),
            favoritesOnly = state.favoritesOnly,
            readyOffline = state.readyOffline,
        ),
        localCount = state.localCount,
        cachedCount = state.cachedCount,
        spotifyCount = state.spotifyCount,
        localOnly = state.localOnly || state.readyOffline,
        favoritesOnly = state.favoritesOnly,
        localScanning = state.localState == ProviderState.LOADING,
        spotifyConnected = state.spotifyConnected,
        spotifyLoading = state.spotifyLoading,
        spotifySavedAtMs = state.spotifySavedAtMs,
        onRefreshSpotify = onRefreshSpotify,
        sortLabel = state.songSort.shortLabel(),
        sortMenuOpen = sortMenuOpen,
        onSortMenuOpen = onSortMenuOpen,
        onSortMenuDismiss = onSortMenuDismiss,
        onSortSelected = onSortSelected,
        currentSort = state.songSort,
        // Search only filters what is shown; chips define the queue, same as row taps and Enter.
        playLabel = when {
            state.needle.isNotEmpty() -> "Play all ${queueSongs.size}"
            state.favoritesOnly -> "Play favorites"
            state.readyOffline -> "Play offline"
            else -> "Play all"
        },
        onPlay = { onPlayTracks(queueSongs, 0) },
        showActions = true,
        // The chips' songs, exactly what Play all plays; search text never narrows it.
        onShuffle = { onShuffleTracks(queueSongs) }.takeIf { queueSongs.isNotEmpty() },
        modifier = modifier,
    )
}
