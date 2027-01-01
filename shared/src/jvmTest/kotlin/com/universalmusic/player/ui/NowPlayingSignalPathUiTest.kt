package com.universalmusic.player.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.playback.AudioOutputFormat
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.Levelling
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.ui.screens.ProviderQualityRow
import com.universalmusic.player.ui.screens.audioSignalPath
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.folioPalette
import com.universalmusic.player.ui.theme.skinTokens
import com.universalmusic.player.ui.theme.tidelightPalette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NowPlayingSignalPathUiTest {
    @Test fun phoneDay() = checkPath(phone = true, dark = false)
    @Test fun phoneTwilight() = checkPath(phone = true, dark = true)
    @Test fun desktopLight() = checkPath(phone = false, dark = false)
    @Test fun desktopDark() = checkPath(phone = false, dark = true)

    private fun checkPath(phone: Boolean, dark: Boolean) = runDesktopComposeUiTest(
        width = if (phone) 360 else 900,
        height = if (phone) 720 else 420,
    ) {
        val song = track("Ghost", "Suisei", provider = ProviderId.LOCAL)
        val source = song.sources.single().copy(
            quality = AudioQuality(QualityTier.LOSSLESS, "flac", sampleRateHz = 96_000, bitDepth = 24),
            handle = PlaybackHandle.Url("/music/ghost.flac"),
        )
        val resolved = ResolvedPlayback(song, source, emptyList(), "Best available · Local")
        val now = MutableStateFlow(NowPlayingState(track = song, resolved = resolved, levelling = Levelling.Applied(-4.5)))
        val eq = MutableStateFlow<TrackEq?>(null)
        val enabled = mutableStateOf(true)
        val palette = if (phone) tidelightPalette(FolioTint.FOLIO, dark) else folioPalette(FolioTint.FOLIO, dark)
        val tokens = skinTokens(if (phone) Skin.TIDELIGHT else Skin.CAELESTIA, phone = phone)
        setContent {
            KainosTheme(palette, tokens) {
                val path = audioSignalPath(now.collectAsState().value, null)
                ProviderQualityRow(path, null, enabled.value, observeEq = { location ->
                    assertEquals("/music/ghost.flac", location)
                    eq
                })
            }
        }
        val badge = onNodeWithText("Lossless · FLAC · 24-bit · 96 kHz")
        assertTrue(badge.getBoundsInRoot().let { it.bottom - it.top >= 48.dp })
        badge.performClick()
        onNodeWithText("Signal path").assertIsDisplayed()
        onNodeWithText("Playing from local file").assertIsDisplayed()
        onNodeWithText("Volume levelled by -4.5 dB from ReplayGain tags").assertExists()
        onNodeWithText("Per-track EQ set to flat").assertExists()
        onNodeWithText("Output format unavailable").assertExists()

        val curve = EqCurve.Flat.withBand(2, 1.0)
        eq.value = TrackEq(auto = curve)
        onNodeWithText("Per-track EQ set to automatic").assertExists()
        eq.value = TrackEq(custom = curve)
        onNodeWithText("Per-track EQ set to custom").assertExists()
        runOnIdle { enabled.value = false }
        onNodeWithText("Per-track EQ is off").assertExists()
        now.value = now.value.copy(outputFormat = AudioOutputFormat("mpv", 48_000, "float", 2))
        onNodeWithText("mpv output · float · 48 kHz · Stereo").performScrollTo().assertIsDisplayed()
        onNodeWithText("The system mixer", substring = true).performScrollTo().assertIsDisplayed()
        onNodeWithText("Close").performClick()
        onNodeWithText("Signal path").assertDoesNotExist()
        onNodeWithText("Details").performClick()
        onNodeWithText("Signal path").assertIsDisplayed()
        now.value = NowPlayingState(track = song)
        onNodeWithText("Source chosen on Play").assertIsDisplayed()
        onNodeWithText("Per-track EQ unknown").assertExists()
        onNodeWithText("Close").performClick()
        onNodeWithText("quality checked on play").performClick()
        onNodeWithText("Source chosen on Play").assertIsDisplayed()
        onNodeWithText("mpv output", substring = true).assertDoesNotExist()
    }
}
