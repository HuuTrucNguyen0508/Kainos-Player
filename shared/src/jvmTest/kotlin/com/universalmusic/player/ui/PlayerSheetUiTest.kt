package com.universalmusic.player.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.ui.components.MiniPlayerBar
import com.universalmusic.player.ui.screens.NowPlayingArtworkFrame
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel

@OptIn(ExperimentalTestApi::class)
class PlayerSheetUiTest {
    @Test fun coverTracksTheMeasuredMidpointInRootCoordinates() = runComposeUiTest {
        lateinit var sheet: PlayerSheetState
        setContent {
            val scope = rememberCoroutineScope()
            sheet = remember {
                PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO)).apply {
                    mini = Rect(20f, 400f, 60f, 440f)
                }
            }
            Box(Modifier.size(500.dp)) {
                PlayerLayers(sheet, false, player = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        NowPlayingArtworkFrame("Cover", null, Color.Blue, Modifier.size(200.dp))
                    }
                }, queue = {}, notice = {}, scaffold = {})
            }
        }
        runOnIdle { sheet.move(-250f) }
        val cover = onNodeWithContentDescription("Cover").fetchSemanticsNode().boundsInRoot
        assertEquals(Rect(85f, 275f, 205f, 395f), cover)
    }

    @Test fun slipTapAndSwipesExcludeButtonsAndCancelWithoutClicking() = runComposeUiTest {
        val actions = mutableListOf<String>()
        val enabled = mutableStateOf(false)
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO)) }
            MiniPlayerBar("Song", "Artist", null, false, null,
                onOpen = { actions += "open" }, onToggle = { actions += "toggle" },
                onNext = { actions += "next" }, onPrevious = { actions += "previous" },
                sheet = sheet, canSkipNext = enabled.value, modifier = Modifier.testTag("mini"))
        }
        val card = onNodeWithTag("mini")
        card.performTouchInput { down(center); moveBy(Offset(1f, 1f)); up() }
        onNodeWithContentDescription("Play").performTouchInput { click() }
        onNodeWithContentDescription("Next").performTouchInput { click() }
        card.performTouchInput { swipeLeft() }
        card.performTouchInput { down(center); moveBy(Offset(-width * .4f, 0f)); up() }
        card.performTouchInput {
            down(center)
            moveBy(Offset(width * .4f, 0f))
            down(1, center)
            up(1)
            up()
        }
        waitForIdle()
        assertEquals(listOf("open", "toggle"), actions)
        enabled.value = true
        waitForIdle()
        card.performTouchInput { down(center); moveBy(Offset(-width * .4f, 0f)); up() }
        card.performTouchInput { down(centerLeft + Offset(32f, 0f)); moveBy(Offset(width * .4f, 0f)); up() }
        onNodeWithContentDescription("Next").performTouchInput { click() }
        waitForIdle()
        assertEquals(listOf("open", "toggle", "next", "previous", "next"), actions)
    }

    @Test fun bothSystemEdgesKeepTheirGestures() = runComposeUiTest {
        var skips = 0
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(500f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO)) }
            Box(Modifier.fillMaxSize().testTag("card").miniGestures(
                sheet, { null }, { skips++ }, { skips++ }, WindowInsets(50, 0, 50, 0),
            ))
        }
        onNodeWithTag("card").performTouchInput {
            swipe(centerLeft + Offset(8f, 0f), center)
            swipe(centerRight - Offset(8f, 0f), center)
        }
        assertEquals(0, skips)
    }

    @Test fun reverseLiftScrollAndQueuePreservePlaybackAndLayerOrder() = runComposeUiTest {
        val sessionScope = CoroutineScope(Dispatchers.Unconfined)
        val engine = DelayedSeekEngine()
        val session = PlayerSession(engine, DefaultSourceResolver(), sessionScope)
        val song = track("Sea", "Mira", provider = ProviderId.LOCAL)
        session.play(song)
        val generation = engine.state.value.playGeneration
        val identity = session.nowPlaying.value.queueItemId
        val open = mutableStateOf(false)
        val queue = mutableStateOf(false)
        var taps = 0
        lateinit var sheet: PlayerSheetState
        lateinit var scroll: androidx.compose.foundation.ScrollState
        try {
            setContent {
                val scope = rememberCoroutineScope()
                sheet = remember { PlayerSheetState(500f, open, scope, skinTokens(Skin.FOLIO)) }
                Box(Modifier.size(500.dp)) {
                    PlayerLayers(sheet, queue.value, player = {
                        scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().testTag("player").verticalScroll(scroll)) {
                            Text("Open queue", Modifier.clickable { queue.value = true })
                            Box(Modifier.height(1200.dp))
                            Text("Details")
                        }
                    }, queue = {
                        Text("Back", Modifier.clickable { queue.value = false })
                    }, notice = {
                        Box(Modifier.align(Alignment.BottomCenter)) { TrackActionNoticePill("Track added") }
                    }) { modifier ->
                        Box(modifier.size(500.dp).testTag("library").clickable { taps++ }) {
                            Box(Modifier.align(Alignment.BottomCenter).slideBar(sheet)) {
                                DesktopMiniPlayer(session, song, { false }, { sheet.settle(true) }, sheet)
                            }
                        }
                    }
                }
            }
            val library = onNodeWithTag("library")
            library.performTouchInput {
                down(Offset(180f, 460f))
                moveBy(Offset(0f, -250f))
            }
            waitForIdle()
            assertTrue(sheet.fraction in .45f.. .55f)
            onRoot().performTouchInput { moveBy(Offset(0f, 200f)); up() }
            library.assertExists()
            assertEquals(0f, sheet.fraction)
            library.performTouchInput { swipe(Offset(180f, 460f), Offset(180f, 40f)) }
            onNodeWithTag("player").assertExists()
            library.assertDoesNotExist()
            onNodeWithText("Track added").assertIsDisplayed()
            mainClock.advanceTimeBy(600)
            onNodeWithTag("player").performTouchInput { swipe(Offset(180f, 380f), Offset(180f, 20f)) }
            waitForIdle()
            assertTrue(scroll.value > 100, "scroll was ${scroll.value}")
            onNodeWithTag("player").performTouchInput { swipe(center, center + Offset(0f, 100f)) }
            waitForIdle()
            assertEquals(1f, sheet.fraction)
            onNodeWithText("Open queue").performScrollTo().performClick()
            onNodeWithTag("player").assertDoesNotExist()
            onNodeWithText("Track added").assertIsDisplayed()
            onNodeWithText("Back").performClick()
            onNodeWithTag("player").assertExists()
            onNodeWithTag("player").performTouchInput { swipe(Offset(180f, 20f), Offset(180f, 430f)) }
            library.assertExists()
            assertEquals(0, taps)
            assertEquals(generation, engine.state.value.playGeneration)
            assertEquals(identity, session.nowPlaying.value.queueItemId)
        } finally {
            sessionScope.cancel()
        }
    }
}
