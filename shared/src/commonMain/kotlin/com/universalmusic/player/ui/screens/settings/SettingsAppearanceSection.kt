package com.universalmusic.player.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import com.universalmusic.player.ui.components.KainosChip
import com.universalmusic.player.ui.components.LedgerRow
import com.universalmusic.player.ui.components.SectionRule
import com.universalmusic.player.ui.theme.AccentSlot
import com.universalmusic.player.ui.theme.LocalKainosPalette
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.data.settings.NowPlayingDock
import com.universalmusic.player.data.settings.SkinChoice
import com.universalmusic.player.data.settings.ThemeMode
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.LocalFollowingCaelestia
import com.universalmusic.player.ui.theme.folioPalette
import com.universalmusic.player.ui.theme.tidelightPalette

@Composable
internal fun SettingsAppearanceSection(presenter: SettingsPreferencesPresenter, platform: String = platformLabel()) {
    val settings by presenter.state.collectAsState()
    val desktop = platform != "Android"
    val stillwater = desktop && LocalSkinTokens.current.skin == Skin.STILLWATER
    val hidden = if (desktop) SkinChoice.TIDELIGHT else SkinChoice.STILLWATER
    val selectedSkin = when {
        settings.skin != hidden -> settings.skin
        desktop -> SkinChoice.PLATFORM_DEFAULT
        else -> SkinChoice.FOLIO
    }
    val following = LocalFollowingCaelestia.current
    SectionRule("Skin")
    val choices: @Composable () -> Unit = {
        SkinChoice.entries.forEach { skin ->
            if (skin == hidden) return@forEach
            KainosChip(
                selected = selectedSkin == skin,
                onClick = { presenter.change { it.copy(skin = skin) } },
                label = when (skin) {
                    SkinChoice.PLATFORM_DEFAULT -> if (desktop) "Match desktop" else "Platform default"
                    SkinChoice.FOLIO -> "Folio"
                    SkinChoice.CAELESTIA -> "Caelestia"
                    SkinChoice.FROST -> "Frost"
                    SkinChoice.NYX -> "Nyx"
                    SkinChoice.STILLWATER -> "Stillwater"
                    SkinChoice.TIDELIGHT -> "Tidelight"
                },
                accent = when (skin) {
                    SkinChoice.PLATFORM_DEFAULT -> AccentSlot.Gray
                    SkinChoice.FOLIO -> AccentSlot.Orange
                    SkinChoice.CAELESTIA -> AccentSlot.Purple
                    SkinChoice.FROST -> AccentSlot.Gray
                    SkinChoice.NYX -> AccentSlot.Purple
                    SkinChoice.STILLWATER, SkinChoice.TIDELIGHT -> AccentSlot.Teal
                },
            )
        }
    }
    if (desktop) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices() }
    } else {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices() }
    }
    Text(
        if (stillwater) "Stillwater uses its own dark colours and coastal wallpaper."
        else if (desktop) "Match desktop follows your current skin. In light mode it uses Frost Light for a Nyx desktop."
        else "Platform default uses Tidelight. Choose a skin to change the style.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (desktop && !stillwater) {
        DesktopToggle("Follow desktop colours", "Folio always uses your saved tint.", settings.followCaelestiaScheme) {
            presenter.change { current -> current.copy(followCaelestiaScheme = it) }
        }
    }
    if (!stillwater) AppearanceColours(presenter, desktop, following)
    DesktopLayoutSettings(presenter, desktop)
}

@Composable
private fun AppearanceColours(presenter: SettingsPreferencesPresenter, desktop: Boolean, following: Boolean) {
    val settings by presenter.state.collectAsState()
    val palette = LocalKainosPalette.current
    val nyxExplicit = settings.skin == SkinChoice.NYX
    SectionRule("Light or dark")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ThemeMode.entries.forEach { mode ->
            KainosChip(
                selected = settings.themeMode == mode,
                onClick = { presenter.change { it.copy(themeMode = mode) } },
                label = mode.name.lowercase().replaceFirstChar { it.uppercase() },
                enabled = !following && !nyxExplicit,
            )
        }
    }
    when {
        nyxExplicit -> Text("Nyx is dark only", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        following -> Text("The desktop decides light or dark", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    var showTints by remember { mutableStateOf(false) }
    if (desktop) {
        DesktopDisclosure("Tint", "${settings.tint.title} · Used by Folio and when desktop colours are unavailable or off.",
            showTints) { showTints = !showTints }
    } else {
        SectionRule("Tint") {
            Text("same set as the launcher", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "Choose the app's colours.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!desktop || showTints) {
        val dark = when (settings.themeMode) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
        }
        Column(Modifier.selectableGroup()) {
            FolioTint.entries.forEach { tint ->
                val tide = LocalSkinTokens.current.skin == Skin.TIDELIGHT
                val preview = if (tide) tidelightPalette(tint, dark)
                    else folioPalette(tint, dark)
                val selected = settings.tint == tint
                LedgerRow(
                    modifier = Modifier.selectable(selected, role = Role.RadioButton) {
                        presenter.change { it.copy(tint = tint) }
                    },
                    highlighted = selected,
                ) {
                    RadioButton(selected, onClick = null)
                    Column(Modifier.weight(1f)) {
                        Text(if (tide && tint == FolioTint.FOLIO) "Hanami" else tint.title, style = MaterialTheme.typography.bodyLarge)
                        Text(if (tide && tint == FolioTint.FOLIO) "Cream by day, plum at twilight" else tint.blurb, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            preview.ground, preview.scheme.primary, preview.scheme.onBackground,
                            preview.accents.teal, preview.accents.pink, preview.accents.yellow,
                        ).forEach { swatch ->
                            Box(
                                Modifier.size(18.dp)
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .background(swatch)
                                    .border(1.dp, palette.hair, MaterialTheme.shapes.extraSmall),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopLayoutSettings(presenter: SettingsPreferencesPresenter, desktop: Boolean) {
    val settings by presenter.state.collectAsState()
    SectionRule("Desktop layout")
    if (desktop) {
        DesktopToggle("Compact desktop player", "Show the mini bar. Select it to open Now Playing.", settings.compactMode) {
            presenter.change { current -> current.copy(compactMode = it) }
        }
    } else {
        SettingToggle("Compact desktop player", settings.compactMode) {
            presenter.change { current -> current.copy(compactMode = it) }
        }
        Text(
            "On desktop, hide the Now Playing side pane and use a compact bar instead. " +
                "Open Now Playing from the bar when you want the full pane. Phone layout is unchanged.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (desktop) {
        Text("Desktop player position", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NowPlayingDock.entries.forEach { dock ->
                KainosChip(
                    selected = settings.nowPlayingDock == dock,
                    onClick = { presenter.change { it.copy(nowPlayingDock = dock) } },
                    label = when (dock) {
                        NowPlayingDock.AUTO -> "Automatic"
                        NowPlayingDock.LEFT -> "Left"
                        NowPlayingDock.RIGHT -> "Right"
                        NowPlayingDock.TOP -> "Top"
                        NowPlayingDock.BOTTOM -> "Bottom"
                    },
                )
            }
        }
        Text(
            "Automatic keeps the player on the right, or along the bottom of a tall window. " +
                "You can also drag the player by its grip to any edge.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val FolioTint.title: String
    get() = when (this) {
        FolioTint.FOLIO -> "Folio"
        FolioTint.EVERFOREST -> "Everforest"
        FolioTint.CATPPUCCIN -> "Catppuccin"
        FolioTint.GRUVBOX -> "Gruvbox"
        FolioTint.NORD -> "Nord"
        FolioTint.ROSE_PINE -> "Rosé Pine"
        FolioTint.TOKYO_NIGHT -> "Tokyo Night"
    }

private val FolioTint.blurb: String
    get() = when (this) {
        FolioTint.FOLIO -> "The launcher default"
        FolioTint.EVERFOREST -> "Soft green paper"
        FolioTint.CATPPUCCIN -> "Cool pastel"
        FolioTint.GRUVBOX -> "Retro warm"
        FolioTint.NORD -> "Arctic blue-grey"
        FolioTint.ROSE_PINE -> "Dusty rose"
        FolioTint.TOKYO_NIGHT -> "Blue night"
    }
