package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.ui.screens.NowPlayingProgress
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.frostPalette
import com.universalmusic.player.ui.theme.skinTokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class NowPlayingProgressUiTest {
    private val song = track("Glass Harbour", "Mira", provider = ProviderId.LOCAL)
    private val now = MutableStateFlow(NowPlayingState(
        track = song, positionMs = 10_000,
        resolved = ResolvedPlayback(song, song.sources.single(), emptyList(), "Local"),
    ))

    @Test fun seekHoldsThroughStaleTicksThenFollowsPlayback() = runComposeUiTest {
        var target = 0L
        setContent { Column { NowPlayingProgress(now) { target = it } } }
        onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
        assertEquals(120_000L, target)
        now.value = now.value.copy(positionMs = 11_000)
        onNodeWithText("2:00").assertExists()
        now.value = now.value.copy(positionMs = target)
        waitForIdle()
        now.value = now.value.copy(positionMs = target + 1_000)
        onNodeWithText("2:01").assertExists()
    }

    @Test fun unconfirmedSeekExpiresAndNeverCarriesIntoAnotherQueueEntry() = runComposeUiTest {
        setContent { Column { NowPlayingProgress(now) {} } }
        fun seek() = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
        seek()
        onNodeWithText("2:00").assertExists()
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("0:10").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("0:10").assertExists()
        seek()
        onNodeWithText("2:00").assertExists()
        now.value = now.value.copy(queueItemId = "encore", positionMs = 0)
        onNodeWithText("0:00").assertExists()
    }

    @Test fun elapsedTimeKeepsItsWidthAsDigitsChange() = runComposeUiTest {
        now.value = now.value.copy(positionMs = 71_000)
        setContent {
            KainosTheme(frostPalette(false), skinTokens(Skin.FROST)) {
                Column { NowPlayingProgress(now) {} }
            }
        }
        val narrow = onNodeWithText("1:11").getBoundsInRoot().let { it.right - it.left }
        now.value = now.value.copy(positionMs = 228_000)
        assertEquals(narrow, onNodeWithText("3:48").getBoundsInRoot().let { it.right - it.left })
    }

    @Test fun bufferingLeavesTheControlsBelowTheSliderInPlace() = runComposeUiTest {
        setContent {
            Column {
                NowPlayingProgress(now) {}
                Text("Transport")
            }
        }
        val resting = onNodeWithText("Transport").getBoundsInRoot()
        now.value = now.value.copy(buffering = true)
        onNodeWithText("Loading audio…").assertExists()
        assertEquals(resting, onNodeWithText("Transport").getBoundsInRoot())
        now.value = now.value.copy(buffering = false)
        onNodeWithText("Loading audio…").assertDoesNotExist()
        assertEquals(resting, onNodeWithText("Transport").getBoundsInRoot())
    }
}
