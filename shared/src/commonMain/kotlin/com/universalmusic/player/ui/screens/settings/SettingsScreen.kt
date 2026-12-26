package com.universalmusic.player.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.ui.components.KainosChip
import com.universalmusic.player.ui.rememberTabScrollState

@Composable
internal fun SettingsScreen(container: AppContainer, target: SettingsTarget?, desktopSection: MutableState<String>?) {
    val scope = rememberCoroutineScope()
    val preferences = remember(container) { SettingsPreferencesPresenter.from(container, scope) }
    val folders = remember(container) { SettingsFoldersPresenter.from(container, scope) }
    val connect = remember(container) { SettingsConnectPresenter.from(container, scope) }
    val sync = remember(container) { SettingsSyncPresenter.from(container, scope) }
    val advanced = remember(container) { SettingsAdvancedPresenter.from(container, scope) }
    val backup = remember(container) { SettingsBackupPresenter.retainedFor(container) }
    val sources = remember(container) { SourcesPresenter.from(container, scope) }
    SettingsFrame(target, desktopSection = desktopSection) { section, visible ->
        when (section) {
            SettingsSection.Playback -> SettingsPlaybackSection(preferences)
            SettingsSection.Library -> SettingsLibrarySection(preferences)
            SettingsSection.Appearance -> SettingsAppearanceSection(preferences)
            SettingsSection.Sources -> SettingsSourcesSection(folders, connect, sources, visible)
            SettingsSection.Devices -> SettingsDevicesSection(preferences, sync, visible)
            SettingsSection.Downloads -> DownloadsSection(container)
            SettingsSection.Backup -> SettingsBackupSection(backup)
            SettingsSection.Advanced -> SettingsAdvancedSection(advanced, sync)
        }
    }
}

@Composable
internal fun rememberSettingsSection(target: SettingsTarget?): MutableState<String> {
    val section = rememberSaveable { mutableStateOf((target?.section ?: SettingsSection.Playback).name) }
    LaunchedEffect(target) { target?.let { section.value = it.section.name } }
    return section
}

/**
 * Desktop shows one page at a time. Android keeps its chips and wide board.
 * Opening at [target] selects its section; a later change of target does too.
 */
@Composable
internal fun SettingsFrame(
    target: SettingsTarget?,
    platform: String = platformLabel(),
    desktopSection: MutableState<String>? = null,
    content: @Composable (SettingsSection, visible: Boolean) -> Unit,
) {
    var sectionName by desktopSection ?: rememberSettingsSection(target)
    val section = SettingsSection.entries.firstOrNull { it.name == sectionName } ?: SettingsSection.Playback
    CompositionLocalProvider(LocalSettingsArrival provides target) {
        if (platform == "Linux") {
            DesktopSettingsFrame(section, { sectionName = it.name }, content)
            return@CompositionLocalProvider
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = settingsBoardColumnCount(maxWidth)
            if (columns > 1) {
                SettingsBoard(innerWidth = maxWidth - 40.dp, columnCount = columns, content = content)
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberTabScrollState()).padding(20.dp).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text("Settings", style = if (com.universalmusic.player.ui.theme.isTidelight()) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displaySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SettingsSection.entries.forEach { item ->
                            KainosChip(section == item, { sectionName = item.name }, item.label, accent = item.accent)
                        }
                    }
                    content(section, true)
                }
            }
        }
    }
}

@Composable
internal fun SettingsSourcesSection(
    folders: SettingsFoldersPresenter,
    connect: SettingsConnectPresenter,
    sources: SourcesPresenter,
    /** False while the section sits off screen on the board; the tool check waits until it is seen. */
    visible: Boolean = true,
) {
    val readiness by sources.state.collectAsState()
    // Once per visit, as opening the section always did; the board composes it before it is seen.
    var checked by remember(sources) { mutableStateOf(false) }
    LaunchedEffect(sources, visible) {
        if (visible && !checked) {
            checked = true
            sources.recheck()
        }
    }
    fun of(source: MusicSource) = readiness.first { it.source == source }
    // Setup is read closely, so it keeps a readable measure however wide the window gets.
    Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        SettingsFoldersSection(
            folders,
            of(MusicSource.Local),
            audioPlayerMissing = readiness.any { SourceNeed.AudioPlayer in it.needs },
            sources::recheck,
        )
        SettingsSpotifySection(connect, of(MusicSource.Spotify), sources::recheck)
        SettingsYouTubeSection(connect, of(MusicSource.YouTube), sources::recheck)
    }
}
