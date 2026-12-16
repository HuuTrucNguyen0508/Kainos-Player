package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.queue.QueueEdit
import com.universalmusic.player.ui.components.AccentBadge
import com.universalmusic.player.ui.components.EditableTrackList
import com.universalmusic.player.ui.components.EmptyState
import com.universalmusic.player.ui.components.SectionRule
import com.universalmusic.player.ui.components.SwipeToRemove
import com.universalmusic.player.ui.components.rememberEditableTrackList
import com.universalmusic.player.ui.components.skinGround
import com.universalmusic.player.ui.reportsTextInputFocus
import com.universalmusic.player.ui.theme.AccentSlot
import com.universalmusic.player.ui.theme.Accents

@Composable
fun QueueScreen(
    container: AppContainer,
    /** Desktop keeps its direct remove button beside the shared menu and handle. */
    dense: Boolean = false,
    visible: Boolean = true,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val presenter = remember(container) { QueuePresenter.from(container, scope) }
    val trackActions = LocalTrackActions.current ?: remember(container) { TrackActionsPresenter.from(container) }
    QueueContent(presenter, trackActions, dense, visible, onClose)
}

private fun QueueEdit.message() = when (this) {
    is QueueEdit.Removed -> "Removed $title"
    is QueueEdit.ClearedUpcoming -> "Cleared ${countNoun(count, "upcoming song", "upcoming songs")}"
    is QueueEdit.Cleared -> "Queue cleared"
}

@Composable
internal fun QueueContent(
    presenter: QueuePresenter,
    trackActions: TrackActionsPresenter,
    dense: Boolean,
    visible: Boolean = true,
    onClose: () -> Unit,
) {
    val state = presenter.state.collectAsState().value
    val queue = state.queue
    val orderedItems = state.orderedItems
    var confirmClear by remember(visible) { mutableStateOf(false) }
    var savePlaylistDraft by remember(visible) { mutableStateOf<String?>(null) }
    var saveMessage by remember(visible) { mutableStateOf<String?>(null) }
    // Show new edits only. The session owns Undo, including across radio and shuffle updates.
    val previousEdit = remember(presenter, visible) { presenter.undoableEdit.value }
    val undo by presenter.undoableEdit.collectAsState()
    val playing = queue.current != null
    Column(Modifier.fillMaxSize().skinGround().padding(16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Queue", style = MaterialTheme.typography.headlineMedium)
                if (queue.shuffle) {
                    AccentBadge("Shuffle order", Accents.shuffle, icon = Icons.Default.Shuffle)
                }
            }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close queue") }
        }
        Row {
            TextButton(
                onClick = {
                    savePlaylistDraft = "Queue"
                },
                enabled = orderedItems.isNotEmpty(),
            ) { Text("Save as playlist") }
            TextButton(
                onClick = {
                    if (playing) confirmClear = true else {
                        presenter.clear()
                    }
                },
                enabled = orderedItems.isNotEmpty(),
            ) { Text("Clear") }
        }
        saveMessage?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        if (savePlaylistDraft != null) {
            AlertDialog(
                onDismissRequest = { savePlaylistDraft = null },
                title = { Text("Save queue as playlist") },
                text = {
                    OutlinedTextField(
                        value = savePlaylistDraft!!,
                        onValueChange = { savePlaylistDraft = it },
                        singleLine = true,
                        label = { Text("Playlist name") },
                        modifier = Modifier.fillMaxWidth().reportsTextInputFocus(),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val name = savePlaylistDraft?.trim().orEmpty().ifBlank { "Queue" }
                            saveMessage = presenter.save(name)
                            savePlaylistDraft = null
                        },
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { savePlaylistDraft = null }) { Text("Cancel") }
                },
            )
        }
        undo?.takeUnless { it === previousEdit }?.message()?.let { message ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                TextButton(onClick = { presenter.undo() }) { Text("Undo") }
            }
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Clear the queue?") },
                text = { Text("This stops playback and removes every queued track. You can undo it immediately after.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmClear = false
                            presenter.clear()
                        },
                    ) { Text("Clear queue") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
                },
            )
        }
        if (orderedItems.isEmpty()) {
            EmptyState(
                "Queue is empty",
                "Play a track or add one from Search or Library.",
            )
        } else {
            // Start at the current song on the first measure. A later scroll would build
            // the start of the queue first, then replace those rows during the slide.
            val listState = remember { LazyListState(state.currentRow.coerceAtLeast(0)) }
            // While parked, follow the current song so reopening still starts there.
            LaunchedEffect(visible, state.currentRow) {
                if (!visible) listState.requestScrollToItem(state.currentRow.coerceAtLeast(0))
            }
            val edits = rememberEditableTrackList(listState, state.ids.size)
            val gestures = edits.gestures(state.ids) { from, to ->
                presenter.drop(state.ids, from, to)
            }
            fun preview(row: QueueRow.Song) = orderedItems[edits.previewIndex(row.position, state.ids)].second
            LazyColumn(modifier = gestures, state = listState) {
                items(state.rows.size, key = { index ->
                    when (val row = state.rows[index]) {
                        is QueueRow.Section -> row
                        is QueueRow.Song -> preview(row).id
                    }
                }) { index ->
                    val header = Modifier.padding(top = 8.dp)
                    when (val row = state.rows[index]) {
                        QueueRow.Section.Played -> SectionRule("Played", header)
                        QueueRow.Section.NowPlaying -> SectionRule("Now playing", header)
                        QueueRow.Section.UpNext -> SectionRule("Up next", header) {
                            TextButton(onClick = presenter::clearUpcoming) { Text("Clear upcoming") }
                        }
                        QueueRow.Section.Radio -> SectionRule(
                            radioFooterLabel(requireNotNull(state.radio), state.upcomingCount),
                            Modifier.padding(top = 12.dp),
                            accent = AccentSlot.Purple,
                        ) {
                            TextButton(onClick = presenter::stopRadio) { Text("Stop radio") }
                        }
                        is QueueRow.Song -> {
                            val item = preview(row)
                            QueueEntry(
                                item, row.position, state, edits, dense, presenter, trackActions,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LazyItemScope.QueueEntry(
    item: QueueItem,
    position: Int,
    state: QueueUiState,
    edits: EditableTrackList,
    desktop: Boolean,
    presenter: QueuePresenter,
    trackActions: TrackActionsPresenter,
) {
    val current = item.id == state.queue.current?.id
    val title = item.track.title
    fun move(steps: Int) { presenter.move(item.id, steps) }
    fun remove() = presenter.remove(item.id)
    fun swipe() { presenter.swipeRemove(state.ids, item.id) }

    Box(edits.placement(this, item.id)) {
        SwipeToRemove(state.ids, onRemove = if (current) null else ::swipe) { controls ->
            ActionTrackRow(
                track = item.track,
                actions = trackActions,
                onClick = { presenter.play(item.id) },
                compact = true,
                highlighted = current,
                controlsModifier = controls,
                trailing = if (desktop && !current) {
                    { IconButton(onClick = ::remove) { Icon(Icons.Default.Close, "Remove $title") } }
                } else null,
                dragHandle = { edits.Handle(item.id, title) },
                extras = buildList {
                    if (position > 0) add(TrackMenuExtra("Move up", Icons.Default.KeyboardArrowUp) { move(-1) })
                    if (position < state.ids.lastIndex) {
                        add(TrackMenuExtra("Move down", Icons.Default.KeyboardArrowDown) { move(1) })
                    }
                    add(TrackMenuExtra("Remove", Icons.Default.Close, ::remove))
                },
            )
        }
    }
}
