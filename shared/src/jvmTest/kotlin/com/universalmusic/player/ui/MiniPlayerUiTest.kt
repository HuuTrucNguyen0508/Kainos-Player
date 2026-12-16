package com.universalmusic.player.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.universalmusic.player.ui.components.MiniPlayerBar
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
