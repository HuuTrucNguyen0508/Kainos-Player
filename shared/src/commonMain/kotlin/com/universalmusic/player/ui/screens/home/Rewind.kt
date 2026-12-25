package com.universalmusic.player.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.components.LedgerRow
import com.universalmusic.player.ui.components.SectionRule
import com.universalmusic.player.ui.components.Slip
import com.universalmusic.player.ui.theme.Accents

@Composable
internal fun RewindEntryPoint(entries: List<RewindEntry>, onOpen: () -> Unit) {
    if (entries.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open listening history", onClick = onOpen)
            .heightIn(min = 48.dp).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Rewind", style = MaterialTheme.typography.titleMedium)
            entries.take(2).forEach {
                Text(it.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
internal fun RewindList(entries: List<RewindEntry>, listState: LazyListState, onOpen: (CollectionRef) -> Unit) {
    val days = remember(entries) { entries.groupBy { it.day } }
    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        item { Text("Rewind", style = MaterialTheme.typography.headlineMedium) }
        days.forEach { (day, rows) ->
            item("day:$day") { SectionRule(day, Modifier.padding(top = 12.dp).semantics { heading() }, accent = Accents.home) }
            items(rows, key = { "session:${it.sitting.id}" }) { entry ->
                LedgerRow(onClick = { onOpen(CollectionRef.Sitting(entry)) }) {
                    Text(entry.time, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).heightIn(min = 40.dp), verticalArrangement = Arrangement.Center) {
                        if (entry.artists.isNotEmpty()) {
                            Text(entry.artists, style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${songCount(entry.sitting.tracks.size)} · ${lengthLabel(entry.sitting.listenedMs)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SittingHeader(entry: RewindEntry, actions: TrackActionsPresenter, modifier: Modifier = Modifier) {
    val tracks = entry.sitting.tracks
    val loadPaused = LocalRadioBindings.current?.loadPaused
    var save by remember { mutableStateOf(false) }
    Slip(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Rewind", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(entry.title, style = MaterialTheme.typography.headlineSmall)
            if (entry.artists.isNotEmpty()) Text(entry.artists, style = MaterialTheme.typography.bodyLarge)
            Text("${songCount(tracks.size)} · ${lengthLabel(entry.sitting.listenedMs)} listened",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    loadPaused?.invoke(tracks)
                    actions.loadedSitting()
                }, enabled = loadPaused != null) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, null, Modifier.size(18.dp))
                    Text("Load paused", Modifier.padding(start = 6.dp))
                }
                FilledTonalButton(onClick = { save = true }) { Text("Save as playlist") }
                if (tracks.any(actions::canStartRadio)) {
                    StartRadioButton(onRadio = { actions.startRadio(tracks, entry.title) })
                }
            }
        }
    }
    if (save) {
        SavePlaylistDialog("Save as playlist", "Rewind · ${entry.date}, ${entry.time}", onDismiss = { save = false }) {
            actions.saveSitting(it, tracks)
        }
    }
}
