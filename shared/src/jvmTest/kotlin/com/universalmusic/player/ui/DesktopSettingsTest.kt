package com.universalmusic.player.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.domain.model.SourceSelectionMode
import com.universalmusic.player.ui.screens.SettingsFrame
import com.universalmusic.player.ui.screens.SettingsPlaybackSection
import com.universalmusic.player.ui.screens.SettingsPreferencesPresenter
import com.universalmusic.player.ui.screens.SettingsSection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DesktopSettingsTest {
    @Test fun ultrawideStillShowsOnlyTheSelectedSection() = runDesktopComposeUiTest(width = 2800, height = 900) {
        setContent {
            TestTheme {
                SettingsFrame(null) { section, _ -> Text("Page $section") }
            }
        }
        SettingsSection.entries.forEach { section ->
            onNode(hasText(section.label) and hasClickAction()).assertIsDisplayed().performClick()
            onNodeWithText("Page $section").assertIsDisplayed()
            SettingsSection.entries.filterNot { it == section }.forEach { other ->
                onNodeWithText("Page $other").assertDoesNotExist()
            }
        }
    }

    @Test fun narrowDesktopMenuAndQualityChoiceWork() = runDesktopComposeUiTest(width = 430, height = 800) {
        val settings = MutableStateFlow(AppSettings())
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val prefs = remember { SettingsPreferencesPresenter(settings, { settings.value = it(settings.value) }, scope) }
                SettingsFrame(null) { section, _ ->
                    if (section == SettingsSection.Playback) SettingsPlaybackSection(prefs)
                    else Text("Page $section")
                }
            }
        }
        onNodeWithText("Prefer lossless").assertDoesNotExist()
        onNodeWithText("Quality preference").performClick()
        onNodeWithText("Prefer lossless").performClick()
        waitForIdle()
        assertEquals(SourceSelectionMode.PREFER_LOSSLESS, settings.value.sourceSelection)
        onNodeWithText("Playback").performClick()
        onNodeWithText("Devices and sync").performClick()
        onNodeWithText("Page Devices").assertIsDisplayed()
    }

    @Test fun androidKeepsTheChipsAndInlineQualityChoices() = runDesktopComposeUiTest(width = 390, height = 850) {
        setContent {
            TestTheme {
                val scope = rememberCoroutineScope()
                val prefs = remember { SettingsPreferencesPresenter(MutableStateFlow(AppSettings()), {}, scope) }
                SettingsFrame(null, platform = "Android") { section, _ ->
                    if (section == SettingsSection.Playback) SettingsPlaybackSection(prefs, platform = "Android")
                    else Text("Page $section")
                }
            }
        }
        onNodeWithText("Prefer lossless").assertIsDisplayed()
        onNodeWithText("Library").assertIsDisplayed().performClick()
        onNodeWithText("Page Library").assertIsDisplayed()
    }
}
