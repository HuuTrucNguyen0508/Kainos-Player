package com.universalmusic.player.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.ui.components.MiniPlayerBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val song = track("Glass Harbour", "Mira", provider = ProviderId.LOCAL)
        val engine = DelayedSeekEngine()
        val player = PlayerSession(engine, DefaultSourceResolver(), scope)
        var controlReads = 0
        try {
            player.play(song)
            engine.state.value = engine.state.value.copy(status = EngineStatus.PAUSED)
            setContent {
                DesktopMiniPlayer(player, song, canSkipNext = {
                    controlReads++
                    player.canSkipNext()
                }, onOpen = {})
            }
            fun pixels() = onRoot().captureToImage().toAwtImage().run {
                getRGB(0, 0, width, height, null, 0, width)
            }

            val start = pixels()
            val initial = controlReads
            engine.tick(120_000)
            assertFalse(start.contentEquals(pixels()))
            assertEquals(initial, controlReads)
            engine.state.value = engine.state.value.copy(status = EngineStatus.PLAYING)
            onNodeWithContentDescription("Pause").assertExists()
            assertTrue(controlReads > initial)
        } finally {
            scope.cancel()
        }
    }
}
