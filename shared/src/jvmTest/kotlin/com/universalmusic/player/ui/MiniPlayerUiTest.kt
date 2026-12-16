package com.universalmusic.player.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.ui.components.MiniPlayerBar
import com.universalmusic.player.ui.screens.playbackProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalTestApi::class)
class MiniPlayerUiTest {
    @Test fun bufferingOffersPauseUntilTheStartIsCancelled() = runComposeUiTest {
        val buffering = mutableStateOf(true)
        var toggles = 0
        setContent {
            MiniPlayerBar("Glass Harbour", "Mira", null, isPlaying = false, providerLabel = null,
                onOpen = {}, onToggle = { toggles++; buffering.value = false }, onNext = {},
                buffering = buffering.value)
        }
        onNodeWithContentDescription("Pause").performClick()
        onNodeWithContentDescription("Play").assertExists()
        assertEquals(1, toggles)
    }

    @Test fun positionTicksMoveTheRailWithoutRecomposingTheControls() = runComposeUiTest {
        val now = MutableStateFlow(NowPlayingState(durationMs = 100_000))
        var compositions = 0
        setContent {
            val playback = now.collectAsState()
            val controls = miniPlayerChrome(playback).value
            SideEffect { compositions++ }
            MiniPlayerBar("Glass Harbour", "Mira", null, isPlaying = controls.isPlaying,
                providerLabel = null, onOpen = {}, onToggle = {}, onNext = {},
                durationMs = controls.durationMs,
                progress = { playbackProgress(playback.value.positionMs, controls.durationMs) })
        }
        fun pixels() = onRoot().captureToImage().toAwtImage().run { getRGB(0, 0, width, height, null, 0, width) }

        val start = pixels()
        val initial = compositions
        now.value = now.value.copy(positionMs = 50_000)
        assertFalse(start.contentEquals(pixels()))
        assertEquals(initial, compositions)
        now.value = now.value.copy(isPlaying = true)
        onNodeWithContentDescription("Pause").assertExists()
    }
}
