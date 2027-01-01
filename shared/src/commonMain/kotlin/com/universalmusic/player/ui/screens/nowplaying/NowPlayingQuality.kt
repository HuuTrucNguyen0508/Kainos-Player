package com.universalmusic.player.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.ui.components.AccentBadge
import com.universalmusic.player.ui.components.SourceKind
import com.universalmusic.player.ui.components.SourceMark
import com.universalmusic.player.ui.theme.AccentSlot
import com.universalmusic.player.ui.theme.Accents
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

@Composable
internal fun ProviderQualityRow(
    path: AudioSignalPath,
    syncWarning: String?,
    eqEnabled: Boolean,
    observeEq: (String) -> Flow<TrackEq?>,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            path.providerName?.let { name ->
                val provider = ProviderId.entries.firstOrNull { it.displayName == name }
                if (provider != null) SourceMark(SourceKind.of(provider), name, showIcon = true)
                else Text(name, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            }
            path.qualityLabel?.let { label ->
                var open by remember { mutableStateOf(false) }
                Box(
                    Modifier.clickable(role = Role.Button, onClickLabel = "Show signal path") { open = true }
                        .minimumInteractiveComponentSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    AccentBadge(
                        label,
                        when (path.qualityClass) {
                            QualityClass.HiRes -> Accents.hiRes
                            QualityClass.Cd -> Accents.cdQuality
                            QualityClass.Lossy -> Accents.lossy
                            null -> AccentSlot.Gray
                        },
                        icon = Icons.Default.Info,
                    )
                }
                if (path.actualSourceLabel != null) {
                    TextButton(onClick = { open = true }) { Text("Details") }
                }
                if (open) SignalPathDialog(path, eqEnabled, observeEq, onDismiss = { open = false })
            }
        }
        syncWarning?.let { warning ->
            Text(
                warning,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
internal fun NowPlayingErrorBlock(
    message: String,
    showDiagnostics: Boolean,
    hasFallbacks: Boolean,
    scheme: ColorScheme,
    onRetry: () -> Unit,
    onTryAnother: () -> Unit,
    onToggleDiagnostics: () -> Unit,
) {
    Text(
        message,
        color = scheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 8.dp),
    )
    val actions = @Composable {
        TextButton(onClick = onRetry) { Text("Retry") }
        if (hasFallbacks) {
            TextButton(onClick = onTryAnother) { Text("Try another source") }
        }
        TextButton(onClick = onToggleDiagnostics) {
            Text(if (showDiagnostics) "Hide diagnostics" else "Diagnostics")
        }
    }
    if (com.universalmusic.player.ui.theme.isTidelight()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
}

@Composable
internal fun NowPlayingAvailabilityLine(
    info: TrackAvailabilityInfo,
    scheme: ColorScheme,
    modifier: Modifier = Modifier,
) {
    Text(
        availabilityLine(info),
        style = MaterialTheme.typography.labelMedium,
        color = if (info.status == TrackAvailability.FAILED || info.status == TrackAvailability.UNAVAILABLE) {
            scheme.error
        } else {
            scheme.onSurfaceVariant
        },
        modifier = modifier,
    )
}

@Composable
private fun SignalPathDialog(
    path: AudioSignalPath,
    eqEnabled: Boolean,
    observeEq: (String) -> Flow<TrackEq?>,
    onDismiss: () -> Unit,
) {
    val location = path.equalizerLocation
    val eqLine = when {
        path.actualSourceLabel == null -> "Per-track EQ unknown"
        location == null -> "Per-track EQ unavailable for this source"
        !eqEnabled -> "Per-track EQ is off"
        else -> key(location) {
            val lines = remember(location) {
                observeEq(location).map { eq ->
                    when (equalizerUiState(eq, null).mode) {
                        EqMode.NONE -> "Per-track EQ set to flat"
                        EqMode.AUTO -> "Per-track EQ set to automatic"
                        EqMode.CUSTOM -> "Per-track EQ set to custom"
                    }
                }.catch { emit("Per-track EQ unknown") }
            }
            lines.collectAsState("Checking per-track EQ…").value
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Signal path") },
        textContentColor = MaterialTheme.colorScheme.onSurface,
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ButtonDefaults.IconSpacing * 2),
            ) {
                SignalStage(Icons.Default.MusicNote, "Source") {
                    path.actualSourceLabel?.let { Text(it) }
                    path.sourceNotes.forEachIndexed { index, note ->
                        Text(note, color = if (index == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SignalStage(Icons.Default.GraphicEq, "Processing") {
                    Text(path.levelling)
                    Text(eqLine)
                }
                SignalStage(Icons.AutoMirrored.Filled.VolumeUp, "Engine output") {
                    Text(path.output)
                    Text(
                        "The system mixer or Bluetooth may change the format again.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SignalStage(icon: ImageVector, title: String, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(ButtonDefaults.IconSpacing / 2)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ButtonDefaults.IconSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(ButtonDefaults.IconSize), tint = scheme.primary)
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = scheme.primary)
        }
        content()
    }
}
