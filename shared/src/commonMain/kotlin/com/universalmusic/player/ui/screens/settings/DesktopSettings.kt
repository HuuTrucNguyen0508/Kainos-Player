package com.universalmusic.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.rememberTabScrollState
import com.universalmusic.player.ui.theme.LocalKainosPalette

private val SettingsSection.icon get() = when (this) {
    SettingsSection.Playback -> Icons.Outlined.Equalizer
    SettingsSection.Appearance -> Icons.Outlined.Palette
    SettingsSection.Library -> Icons.Outlined.LibraryMusic
    SettingsSection.Sources -> Icons.Outlined.FolderOpen
    SettingsSection.Devices -> Icons.Outlined.Devices
    SettingsSection.Downloads -> Icons.Outlined.Download
    SettingsSection.Backup -> Icons.Outlined.Backup
    SettingsSection.Advanced -> Icons.Outlined.Tune
}

/** The navigation stays put while the current page scrolls, even in a short player window. */
@Composable
internal fun DesktopSettingsFrame(
    section: SettingsSection,
    select: (SettingsSection) -> Unit,
    content: @Composable (SettingsSection, Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 760.dp
        val gutter = if (maxWidth >= 1040.dp) 48.dp else 20.dp
        Row(Modifier.widthIn(max = 1152.dp).fillMaxSize().padding(horizontal = 20.dp)) {
            if (wide) {
                Column(
                    Modifier.width(256.dp).verticalScroll(rememberScrollState()).padding(vertical = 32.dp)
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Settings", Modifier.padding(start = 16.dp, bottom = 24.dp), style = MaterialTheme.typography.headlineSmall)
                    SettingsSection.entries.forEach { item ->
                        if (item == SettingsSection.Sources || item == SettingsSection.Backup) {
                            HorizontalDivider(Modifier.padding(16.dp), color = LocalKainosPalette.current.hair)
                        }
                        val active = item == section
                        val colors = MaterialTheme.colorScheme
                        val ink = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant
                        Row(
                            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .then(if (active) Modifier.background(colors.secondaryContainer) else Modifier)
                                .selectable(active, role = Role.Tab) { select(item) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(item.icon, null, Modifier.size(22.dp), tint = ink)
                            Text(item.label, style = if (active) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium, color = ink)
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = if (wide) gutter else 0.dp)) {
                if (!wide) SectionPicker(section, select)
                // Keep the content at the same composition position across a resize. A different
                // section gets a fresh scroll position, so it always opens at the top.
                key(section) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberTabScrollState())
                            .padding(top = if (wide) 32.dp else 8.dp, bottom = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (wide) {
                            Text(section.label, Modifier.semantics { heading() }.padding(bottom = 16.dp),
                                style = MaterialTheme.typography.headlineMedium)
                        }
                        content(section, true)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionPicker(section: SettingsSection, select: (SettingsSection) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        Box {
            OutlinedButton(onClick = { open = true }) {
                Text(section.label)
                Icon(Icons.Outlined.ExpandMore, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                SettingsSection.entries.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label) },
                        leadingIcon = { Icon(item.icon, null) },
                        onClick = { open = false; select(item) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DesktopSettingRow(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
internal fun DesktopToggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    DesktopSettingRow(title, detail, Modifier.toggleable(checked, role = Role.Switch, onValueChange = change)) {
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun DesktopDisclosure(title: String, detail: String, expanded: Boolean, onToggle: () -> Unit) {
    DesktopSettingRow(
        title, detail,
        Modifier.clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
    ) {
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
            tint = MaterialTheme.colorScheme.primary)
    }
}
