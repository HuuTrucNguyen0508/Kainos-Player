package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.swipe
import com.universalmusic.player.data.session.toSessionSnapshot
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.ui.components.MiniPlayerBar
import com.universalmusic.player.ui.screens.ActionTrackRow
import com.universalmusic.player.ui.screens.EqualizerDialog
import com.universalmusic.player.ui.screens.NowPlayingProgress
import com.universalmusic.player.ui.screens.NowPlayingTransport
import com.universalmusic.player.ui.screens.repeatDisplay
import com.universalmusic.player.ui.screens.shuffleDisplay
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher

@OptIn(ExperimentalTestApi::class)
class PlayerFeedbackTest {
    private val song = track("Glass Harbour", "Mira", provider = ProviderId.LOCAL)
    private val events = mutableListOf<HapticFeedbackType>()
    private val recorder = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            events += hapticFeedbackType
        }
    }

    private fun expect(type: HapticFeedbackType? = null) {
        assertEquals(listOfNotNull(type), events)
        events.clear()
    }

    @Test fun onlyTransportActionsPulse() = runComposeUiTest {
        var now by mutableStateOf(NowPlayingState())
        var favorite by mutableStateOf(false)
        var shuffle by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                TestTheme {
                    Column {
                        NowPlayingTransport(
                            now.track, now.isPlaying, false, favorite, PlaybackQueue(),
                            repeatDisplay(RepeatMode.OFF), shuffleDisplay(shuffle), false, null,
                            MaterialTheme.colorScheme, {}, {}, {}, { now.track != null },
                            { favorite = !favorite }, {}, { shuffle = !shuffle }, {}, {},
                        )
                    }
                }
            }
        }
        for (label in listOf("Previous", "Play", "Next", "Add to favorites")) {
            onNodeWithContentDescription(label).assertIsNotEnabled().performTouchInput { click() }
        }
        runOnIdle { now = NowPlayingState(track = song) }
        runOnIdle { now = now.copy(isPlaying = true) }
        runOnIdle { now = now.copy(track = song.copy(canonicalId = "next")) }
        runOnIdle { now = now.copy(isPlaying = false) }
        waitForIdle()
        expect()
        for (label in listOf("Previous", "Play", "Next", "Repeat off. Change repeat mode")) {
            onNodeWithContentDescription(label).performClick()
            expect(HapticFeedbackType.Confirm)
        }
        for (label in listOf("Add to favorites", "Turn shuffle on")) {
            onNodeWithContentDescription(label).performClick()
            expect(HapticFeedbackType.ToggleOn)
        }
        for (label in listOf("Remove from favorites", "Turn shuffle off")) {
            onNodeWithContentDescription(label).performClick()
            expect(HapticFeedbackType.ToggleOff)
        }
    }

    @Test fun menuHeartUsesNewState() = runDesktopComposeUiTest(width = 600, height = 600) {
        val actions = RecordedTrackActions()
        setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                TestTheme { ActionTrackRow(song, actions.presenter, onClick = {}) }
            }
        }
        for (label in listOf("Heart", "Remove heart")) {
            onNodeWithContentDescription("More actions for Glass Harbour").performClick()
            onNodeWithText(label, useUnmergedTree = true).performClick()
            waitForIdle()
            expect(if (label == "Heart") HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        }
    }

    @Test fun miniButtonsAndCommittedSwipesPulseOnce() = runComposeUiTest {
        val skips = mutableListOf<String>()
        var enabled by mutableStateOf(false)
        setContent {
            val scope = rememberCoroutineScope()
            val sheet = remember { PlayerSheetState(800f, mutableStateOf(false), scope, skinTokens(Skin.FOLIO), PredictiveBackState()) }
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                TestTheme {
                    MiniPlayerBar("Song", "Artist", null, true, null, {}, {}, { skips += "next" }, canSkipNext = enabled,
                        sheet = sheet, onPrevious = { skips += "previous" }, modifier = Modifier.testTag("mini"))
                }
            }
        }
        val mini = onNodeWithTag("mini")
        mini.performTouchInput { swipe(center, centerLeft) }
        onNodeWithContentDescription("Next").performTouchInput { click() }
        runOnIdle { enabled = true }
        mini.performTouchInput { swipe(center, center.copy(x = center.x * 0.8f), durationMillis = 600) }
        mini.performTouchInput {
            down(0, center)
            moveTo(0, centerLeft)
            down(1, center)
            up(1)
            up(0)
        }
        waitForIdle()
        assertEquals(emptyList(), skips)
        expect()
        mini.performTouchInput { swipe(center, centerLeft) }
        expect(HapticFeedbackType.Confirm)
        mini.performTouchInput { swipe(center, centerRight) }
        expect(HapticFeedbackType.Confirm)
        assertEquals(listOf("next", "previous"), skips)
        for (label in listOf("Pause", "Next")) {
            onNodeWithContentDescription(label).performClick()
            expect(HapticFeedbackType.Confirm)
        }
    }

    @Test fun scrubConfirmsOnlyOnRelease() = runComposeUiTest {
        val now = MutableStateFlow(NowPlayingState(
            track = song, resolved = ResolvedPlayback(song, song.sources.single(), emptyList(), "Local"),
        ))
        var intercept = false
        val seeks = mutableListOf<Long>()
        setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                Column(Modifier.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (intercept) event.changes.forEach { it.consume() }
                        }
                    }
                }) { NowPlayingProgress(now) { seeks += it } }
            }
        }
        val slider = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performTouchInput { down(center); moveTo(centerRight) }
        runOnIdle { intercept = true }
        slider.performTouchInput { moveTo(center); up() }
        runOnIdle { intercept = false }
        assertEquals(emptyList(), seeks)
        expect()
        slider.performTouchInput { down(center); moveTo(centerLeft); moveTo(center) }
        waitForIdle()
        expect()
        slider.performTouchInput { up() }
        waitForIdle()
        assertEquals(1, seeks.size)
        expect(HapticFeedbackType.Confirm)
    }

    @Test fun onlyChangedDetentsTickWithoutBacklog() = runDesktopComposeUiTest(width = 800, height = 700) {
        val clock = TestTimeSource()
        val pending = CompletableDeferred<Unit>()
        setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                TestTheme {
                    EqualizerDialog("local", "Song", true, { flowOf(null) }, { _, _ -> },
                        { _, _ -> pending }, {}, {}, clock)
                }
            }
        }
        val set = onNodeWithContentDescription("31 hertz band").fetchSemanticsNode()
            .config[SemanticsActions.SetProgress].action!!
        runOnIdle {
            set(0.24f)
            set(-0.24f)
            expect()
            set(0.5f)
            expect(HapticFeedbackType.SegmentTick)
            clock += 79.milliseconds
            set(1f)
            expect()
            clock += 1.milliseconds
            set(1f)
            set(1.2f)
            expect()
            set(20f)
            expect(HapticFeedbackType.SegmentTick)
            set(5f)
            set(12f)
            clock += 500.milliseconds
            set(21f)
            expect()
            pending.complete(Unit)
        }
        mainClock.advanceTimeBy(500)
        expect()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun restoreExternalCommandsAndAutomaticAdvanceStaySilent() = runComposeUiTest {
        val engine = DelayedSeekEngine()
        val scope = CoroutineScope(UnconfinedTestDispatcher())
        val session = PlayerSession(engine, DefaultSourceResolver(), scope)
        val tracks = listOf(song, song.copy(canonicalId = "second"), song.copy(canonicalId = "third"))
        try {
            setContent {
                val now by session.nowPlaying.collectAsState()
                CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                    TestTheme {
                        MiniPlayerBar(now.track?.title.orEmpty(), "Mira", null, now.isPlaying, null,
                            {}, session::togglePlayPause, session::skipToNext)
                    }
                }
            }
            val queue = PlaybackQueue(tracks.mapIndexed { i, track -> QueueItem("id$i", track) })
            runOnIdle { session.restorePaused(queue.toSessionSnapshot(0, 0)) }
            onNodeWithContentDescription("Play").assertExists()
            assertEquals(song.canonicalId, session.nowPlaying.value.track?.canonicalId)
            runOnIdle { session.play(tracks) }
            onNodeWithContentDescription("Pause").assertExists()
            runOnIdle { session.skipToNext() }
            assertEquals("second", session.nowPlaying.value.track?.canonicalId)
            runOnIdle { engine.state.value = engine.state.value.copy(status = EngineStatus.ENDED) }
            waitForIdle()
            assertEquals("third", session.nowPlaying.value.track?.canonicalId)
            expect()
        } finally {
            scope.cancel()
        }
    }
}
