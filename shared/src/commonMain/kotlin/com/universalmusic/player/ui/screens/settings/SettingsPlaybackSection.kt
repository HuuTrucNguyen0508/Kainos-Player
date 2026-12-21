package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.model.SourceSelectionMode
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.ui.theme.LocalKainosPalette

@Composable
internal fun SettingsPlaybackSection(presenter: SettingsPreferencesPresenter, platform: String = platformLabel()) {
    if (platform == "Linux") {
        DesktopPlayback(presenter)
        return
    }
    val settings by presenter.state.collectAsState()
        Text("Playback", style = MaterialTheme.typography.titleMedium)
        Text("Quality preference", style = MaterialTheme.typography.labelLarge)
        SourceSelectionMode.entries.filterNot { it.name.startsWith("FORCE") }.forEach { mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(settings.sourceSelection == mode) {
                        presenter.change { it.copy(sourceSelection = mode) }
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = settings.sourceSelection == mode, onClick = {
                    presenter.change { it.copy(sourceSelection = mode) }
                })
                Text(mode.label(), modifier = Modifier.padding(start = 8.dp))
            }
        }
        Text(
            PLAYBACK_BEHAVIOUR_NOTE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingToggle(
            "Even out the volume of local files",
            settings.volumeLevelling,
        ) {
            presenter.change { current -> current.copy(volumeLevelling = it) }
        }
        Text(
            levellingNote(platform),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val equalizerProgress by presenter.equalizerProgress.collectAsState()
        SettingToggle("Per-track equalizer", settings.perTrackEqualizer) {
            presenter.change { current -> current.copy(perTrackEqualizer = it) }
        }
        Text(
            equalizerNote(platform, equalizerProgress.first, equalizerProgress.second),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingToggle(
            "Start the source's radio from Search",
            settings.searchRadioEnabled,
        ) {
            presenter.change { current -> current.copy(searchRadioEnabled = it) }
        }
        Text(
            "A Spotify result continues with Spotify radio and a YouTube result with its YouTube Mix; " +
                "sources are never mixed. Off: the picked track plays, then only same-source results " +
                "from the list. Tracks you queue stay ahead of the radio.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

}

@Composable
internal fun SettingsLibrarySection(presenter: SettingsPreferencesPresenter) {
    val settings by presenter.state.collectAsState()
    if (platformLabel() == "Linux") {
        DesktopToggle("Hide duplicates",
            "Show and play one copy of each recording in Library and Home. Local files take priority. Search still shows every result.",
            settings.libraryHideDuplicates) { enabled ->
            presenter.change { it.copy(libraryHideDuplicates = enabled) }
        }
        return
    }
    Text("Library", style = MaterialTheme.typography.titleMedium)
    SettingToggle("Hide duplicates", settings.libraryHideDuplicates) {
        presenter.change { current -> current.copy(libraryHideDuplicates = it) }
    }
    Text(
        "When a song you have as a file is also liked on Spotify or hearted from YouTube, Library " +
            "and Home show the file once, and Play all plays it once. Matches need the same title, " +
            "artist and length, so live, acoustic and remixed versions stay separate. A heart on " +
            "either copy shows on the one you see. Search always shows every result.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Fixed behaviour with no switch in the app. */
internal const val PLAYBACK_BEHAVIOUR_NOTE =
    "Local files play gaplessly, one into the next. Spotify and YouTube tracks have a short gap. " +
        "Spotify uses its Loud volume normalization."

internal fun equalizerNote(platform: String, analysed: Int, total: Int): String {
    val source = if (platform == "Android") "Home sync brings the curves your desktop measured." else
        "Each local file's tone is measured in the background and given its own curve."
    val progress = if (total > 0) " EQ analysed: $analysed of $total local tracks." else ""
    return "$source Adjust a track's curve from the equalizer button in Now Playing; " +
        "your files are never changed.$progress"
}

internal fun levellingNote(platform: String): String {
    val analysis = if (platform == "Android") "Home sync brings loudness measurements from your desktop." else
        "Local files and downloaded YouTube audio are measured in the background."
    return "Uses ReplayGain tags first, then measured loudness, to play near Spotify's level. " +
        "Quiet tracks are raised only as far as their peaks allow. $analysis " +
        "Files without tags or measurements and streamed YouTube audio play at their own level. " +
        "Now Playing shows the gain applied."
}

@Composable
private fun DesktopPlayback(presenter: SettingsPreferencesPresenter) {
    val settings by presenter.state.collectAsState()
    val progress by presenter.equalizerProgress.collectAsState()
    val (analysed, total) = progress
    var choosing by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }

    Box {
        DesktopDisclosure("Quality preference", settings.sourceSelection.label(), choosing) { choosing = !choosing }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            SourceSelectionMode.entries.filterNot { it.name.startsWith("FORCE") }.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.label()) },
                    leadingIcon = { RadioButton(settings.sourceSelection == mode, onClick = null) },
                    onClick = {
                        presenter.change { it.copy(sourceSelection = mode) }
                        choosing = false
                    },
                )
            }
        }
    }
    DesktopToggle("Even out the volume of local files", "Match the loudness of your tracks to Spotify.",
        settings.volumeLevelling) { enabled ->
        presenter.change { it.copy(volumeLevelling = enabled) }
    }
    DesktopToggle("Per-track equalizer", "Edit each track’s curve in Now Playing." +
        if (total > 0) " $analysed of $total tracks analysed." else "", settings.perTrackEqualizer) { enabled ->
        presenter.change { it.copy(perTrackEqualizer = enabled) }
    }
    HorizontalDivider(color = LocalKainosPalette.current.hair)
    DesktopToggle("Start the source's radio from Search",
        "Play Spotify radio or YouTube Mix next. Turn off to continue with results from that source.",
        settings.searchRadioEnabled) { enabled ->
        presenter.change { it.copy(searchRadioEnabled = enabled) }
    }
    HorizontalDivider(color = LocalKainosPalette.current.hair)
    DesktopDisclosure("How playback works", "Track transitions, volume and equalizer settings.", details) { details = !details }
    if (details) {
        SetupNote(PLAYBACK_BEHAVIOUR_NOTE)
        SetupNote(levellingNote(platformLabel()))
        SetupNote(equalizerNote(platformLabel(), 0, 0))
    }
}
