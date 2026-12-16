package com.universalmusic.player.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.screens.SessionCard
import com.universalmusic.player.ui.screens.SessionFocus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class HomeSessionCardUiTest {
    @Test fun playingSessionReplacesResumeGlyphAndOpensThePlayer() = runComposeUiTest {
        val song = track("Glass Harbour", "Mira", provider = ProviderId.LOCAL)
        val playing = mutableStateOf(false)
        var opened = 0
        setContent {
            SessionCard(SessionFocus.Restored(song, playing.value), onOpenNowPlaying = { opened++ },
                onResume = { playing.value = true }, onPlayLast = { _, _ -> })
        }
        fun glyph(label: String) = onNodeWithContentDescription(label, useUnmergedTree = true)
            .captureToImage().toAwtImage().run { getRGB(0, 0, width, height, null, 0, width) }

        val resume = glyph("Resume")
        playing.value = true
        assertFalse(resume.contentEquals(glyph("Open now playing")))
        onNodeWithContentDescription("Open now playing").performClick()
        assertEquals(1, opened)
    }
}
