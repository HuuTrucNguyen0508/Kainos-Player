package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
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
    fullScreen: Boolean = false,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val bindings = LocalRadioBindings.current
    val presenter = remember(container, bindings) { QueuePresenter.from(container, scope, bindings) }
    val trackActions = LocalTrackActions.current ?: remember(container) { TrackActionsPresenter.from(container) }
    QueueContent(presenter, trackActions, dense, visible, fullScreen, onClose)
}

private fun QueueEdit.message() = when (this) {
    is QueueEdit.Removed -> "Removed $title"
    is QueueEdit.ClearedUpcoming -> "Cleared ${countNoun(count, "upcoming song", "upcoming songs")}"
    is QueueEdit.SmartShuffled -> "Reordered ${countNoun(count, "song", "songs")} by sound"
    is QueueEdit.Cleared -> "Queue cleared"
}

@Composable
internal fun QueueContent(
    presenter: QueuePresenter,
    trackActions: TrackActionsPresenter,
    dense: Boolean,
    visible: Boolean = true,
    fullScreen: Boolean = false,
    onClose: () -> Unit,
) {
    val state = presenter.state.collectAsState().value
    val stationPresenter = presenter.station
    val station = stationPresenter?.state?.collectAsState()?.value
    val queue = state.queue
    val reasons = remember(station?.spec?.reasons, queue.items) { station?.spec?.reasonsIn(queue) }
    val orderedItems = state.orderedItems
    var confirmClear by remember(visible) { mutableStateOf(false) }
    var savePlaylist by remember(visible) { mutableStateOf(false) }
    var saveMessage by remember(visible) { mutableStateOf<String?>(null) }
    // Removal notices are transient. An order change stays undoable when Queue is reopened.
    val previousEdit = remember(presenter, visible) { presenter.undoableEdit.value }
    val undo by presenter.undoableEdit.collectAsState()
    val tide = com.universalmusic.player.ui.theme.isTidelight()
    val playing = queue.current != null
    Column(Modifier.fillMaxSize().skinGround().then(if (tide && fullScreen) Modifier.safeDrawingPadding() else Modifier).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (tide) 0.dp else 16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Queue", style = if (tide) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium)
                if (queue.shuffle) {
                    AccentBadge("Shuffle order", Accents.shuffle, icon = Icons.Default.Shuffle)
                }
            }
            if (visible && station == null && state.radio == null && undo !is QueueEdit.SmartShuffled) {
                val plan by presenter.smartShufflePlan.collectAsState(null)
                plan?.takeIf { it.expected === queue }?.let { edit ->
                    TextButton(onClick = { presenter.smartShuffle(edit) }) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Smart shuffle")
                            Text("${edit.analysed} of ${edit.considered} analysed", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close queue") }
        }
        Row(if (tide) Modifier.fillMaxWidth() else Modifier, horizontalArrangement = if (tide) Arrangement.SpaceBetween else Arrangement.Start) {
            TextButton(
                onClick = {
                    savePlaylist = true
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
        if (savePlaylist) {
            SavePlaylistDialog("Save queue as playlist", "Queue", onDismiss = { savePlaylist = false }) {
                saveMessage = presenter.save(it)
            }
        }
        undo?.takeUnless { it === previousEdit && it !is QueueEdit.SmartShuffled }?.message()?.let { message ->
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
            // Start at the song on first measure. Include its section heading above the
            // taller station rows so a short queue can't expose a clipped heading.
            val anchor = (state.currentRow - if (tide || station != null) 1 else 0).coerceAtLeast(0)
            val listState = remember { LazyListState(anchor) }
            // While parked, follow the current song so reopening still starts there.
            LaunchedEffect(visible, anchor) {
                if (!visible) listState.requestScrollToItem(anchor)
            }
            val edits = rememberEditableTrackList(listState, state.ids.size)
            val gestures = edits.gestures(state.ids) { from, to ->
                presenter.drop(state.ids, from, to)
            }
            fun preview(row: QueueRow.Song) = orderedItems[edits.previewIndex(row.position, state.ids)].second
            LazyColumn(modifier = Modifier.weight(1f).then(gestures), state = listState) {
                items(state.rows.size, key = { index ->
                    when (val row = state.rows[index]) {
                        is QueueRow.Section -> row
                        is QueueRow.Song -> preview(row).id
                    }
                }) { index ->
                    val header = Modifier.padding(top = 8.dp)
                    when (val row = state.rows[index]) {
                        QueueRow.Section.Played -> SectionRule("Played", header)
                        QueueRow.Section.NowPlaying -> if (tide) {
                            Text("Now playing", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,
                                RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).padding(start = 12.dp, top = 10.dp),
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        } else SectionRule("Now playing", header)
                        QueueRow.Section.UpNext -> SectionRule("Up next", header) {
                            TextButton(onClick = presenter::clearUpcoming) { Text("Clear upcoming") }
                        }
                        QueueRow.Section.Radio -> if (station == null) SectionRule(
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
                                reasons?.get(item.track.canonicalId)?.line(compact = true)
                                    // The radio icon already says it, and the phone row has no room for the word.
                                    ?.let { if (tide) it.removeSuffix(" radio") else it },
                            )
                        }
                    }
                }
            }
        }
        if (station != null) {
            // Keep the footer reachable even with hundreds of upcoming songs. Leave space for
            // the list on short windows, where the controls can scroll independently.
            StationFooter(
                station,
                onChange = { stationPresenter.change(station.spec.id, it) },
                onStop = presenter::stopRadio,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
internal fun SavePlaylistDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text("Playlist name") },
                modifier = Modifier.fillMaxWidth().reportsTextInputFocus(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(draft.trim().ifBlank { initial })
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
    reason: String?,
) {
    val current = item.id == state.queue.current?.id
    val title = item.track.title
    fun move(steps: Int) { presenter.move(item.id, steps) }
    fun remove() = presenter.remove(item.id)
    fun swipe() { presenter.swipeRemove(state.ids, item.id) }

    val tide = com.universalmusic.player.ui.theme.isTidelight()
    val scheme = MaterialTheme.colorScheme
    val decoration = when {
        !tide -> Modifier
        current -> Modifier.background(scheme.surface, RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))
            .padding(bottom = 4.dp)
        else -> Modifier.drawBehind {
            drawLine(scheme.outlineVariant, Offset(0f, size.height), Offset(size.width, size.height))
        }
    }
    Box(edits.placement(this, item.id).then(decoration)) {
        SwipeToRemove(state.ids, onRemove = if (current) null else ::swipe) { controls ->
            ActionTrackRow(
                track = item.track,
                actions = trackActions,
                onClick = { presenter.play(item.id) },
                compact = true,
                highlighted = current,
                reason = reason,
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
