package com.universalmusic.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Check
import com.universalmusic.player.ui.theme.isTidelight
import com.universalmusic.player.ui.components.TideCurve
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioDistance
import com.universalmusic.player.domain.radio.RadioFamiliarity
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens

@Composable
internal fun StationFooter(
    station: StationUiState,
    onChange: ((RadioDials) -> RadioDials) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val tide = isTidelight()
    Column(
        modifier.widthIn(max = 640.dp).fillMaxWidth().layout { measurable, constraints ->
            val footer = measurable.measure(constraints.copy(maxHeight = constraints.maxHeight / 2))
            layout(footer.width, footer.height) { footer.placeRelative(0, 0) }
        }.then(if (tide) Modifier.clip(TideCurve).background(scheme.primaryContainer)
            .padding(horizontal = 14.dp, vertical = 10.dp) else Modifier)
            .verticalScroll(rememberScrollState()),
    ) {
        if (!tide) HorizontalDivider(color = LocalKainosPalette.current.rule)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Radio, null, Modifier.size(22.dp), tint = scheme.primary)
            Column(Modifier.weight(1f)) {
                Text(station.spec.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val note = when {
                    station.updating -> "Finding songs…"
                    !station.spec.dry -> null
                    station.dials.familiarity == RadioFamiliarity.MINE -> "No more matches in My music"
                    else -> "No more songs that are new to you"
                }
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
            TextButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) { Text("Stop radio") }
        }
        Dial("Familiarity", RadioFamiliarity.entries, station.dials.familiarity, label = {
            when (it) {
                RadioFamiliarity.MINE -> "My music"
                RadioFamiliarity.MIXED -> "Mixed"
                RadioFamiliarity.NEW -> "New to me"
            }
        }) { value -> onChange { it.copy(familiarity = value) } }
        Dial("Distance", RadioDistance.entries, station.dials.distance, label = {
            when (it) {
                RadioDistance.CLOSE -> "Close"
                RadioDistance.BALANCED -> "Balanced"
                RadioDistance.FAR -> "Far"
            }
        }) { value -> onChange { it.copy(distance = value) } }
    }
}

@Composable
private fun <T> Dial(title: String, values: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tide = isTidelight()
    val shape = if (tide) RoundedCornerShape(50) else RoundedCornerShape(LocalSkinTokens.current.rounding.normal)
    Text(title, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
    Row(Modifier.fillMaxWidth().selectableGroup().background(if (tide) scheme.surface else scheme.onSurface.copy(alpha = .06f), shape),
        verticalAlignment = Alignment.CenterVertically) {
        for (value in values) {
            val active = value == selected
            Box(
                Modifier.weight(1f).clip(shape)
                    .then(if (active) Modifier.background(scheme.primary) else Modifier)
                    .selectable(active, role = Role.RadioButton, onClick = { onSelect(value) })
                    .heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tide && active) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = scheme.onPrimary)
                    Text(label(value), style = if (tide) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center, color = if (active) scheme.onPrimary else scheme.onSurface)
                }
            }
        }
    }
}
