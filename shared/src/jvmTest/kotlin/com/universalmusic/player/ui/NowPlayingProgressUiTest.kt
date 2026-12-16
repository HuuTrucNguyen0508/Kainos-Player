package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineState
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlaybackEngine
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.ui.screens.NowPlayingProgress
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.frostPalette
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher

@OptIn(ExperimentalTestApi::class)
class NowPlayingProgressUiTest {
    private val song = track("Glass Harbour", "Mira", provider = ProviderId.LOCAL)
    private val now = MutableStateFlow(NowPlayingState(
        track = song, positionMs = 10_000,
        resolved = ResolvedPlayback(song, song.sources.single(), emptyList(), "Local"),
    ))

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun seekHoldsThroughStaleTicksThenFollowsPlayback() = runComposeUiTest {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(UnconfinedTestDispatcher(scheduler))
        val engine = DelayedSeekEngine()
        val session = PlayerSession(engine, DefaultSourceResolver(), scope)
        try {
            session.play(song)
            engine.tick(10_000)
            setContent { Column { NowPlayingProgress(session.nowPlaying, session::seekTo) } }
            fun seek() {
                onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                    .performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
                assertEquals(120_000L, engine.target)
                onNodeWithText("2:00").assertExists()
            }
            seek()
            engine.tick(120_000)
            engine.tick(11_000)
            onNodeWithText("2:00").assertExists()
            engine.tick(121_000)
            onNodeWithText("2:01").assertExists()
            engine.tick(124_000)
            onNodeWithText("2:04").assertExists()

            seek()
            scheduler.advanceTimeBy(1_500)
            scheduler.runCurrent()
            onNodeWithText("2:04").assertExists()
            engine.tick(125_000)
            onNodeWithText("2:05").assertExists()

            seek()
            session.skipToPrevious()
            onNodeWithText("0:00").assertExists()
            engine.tick(300)
            assertEquals(300L, session.nowPlaying.value.positionMs)

            session.setRepeat(RepeatMode.ONE)
            seek()
            engine.state.value = engine.state.value.copy(status = EngineStatus.ENDED)
            onNodeWithText("0:00").assertExists()
            engine.tick(1_000)
            onNodeWithText("0:01").assertExists()

            seek()
            session.play(song.copy(canonicalId = "encore"))
            onNodeWithText("0:00").assertExists()
        } finally {
            scope.cancel()
        }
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

    @Test fun loadingKeepsSpaceOnBothSidesWhenLengthIsUnknown() = runComposeUiTest {
        now.value = now.value.copy(track = song.copy(durationMs = null), buffering = true)
        setContent { Column(Modifier.width(320.dp)) { NowPlayingProgress(now) {} } }

        val elapsed = onNodeWithText("0:10").getBoundsInRoot()
        val loading = onNodeWithText("Loading audio…").getBoundsInRoot()
        val duration = onNodeWithText("Length shown once playing").getBoundsInRoot()
        assertEquals(8.dp, loading.left - elapsed.right)
        assertEquals(8.dp, duration.left - loading.right)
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
        val loading = onNodeWithText("Loading audio…").getBoundsInRoot()
        val elapsed = onNodeWithText("0:10").getBoundsInRoot()
        assertEquals(elapsed.top, loading.top)
        assertEquals(resting, onNodeWithText("Transport").getBoundsInRoot())
        now.value = now.value.copy(buffering = false)
        onNodeWithText("Loading audio…").assertDoesNotExist()
        onNodeWithText("").assertDoesNotExist()
        assertEquals(resting, onNodeWithText("Transport").getBoundsInRoot())
    }
}

internal class DelayedSeekEngine : PlaybackEngine {
    override val state = MutableStateFlow(EngineState())
    var target: Long? = null

    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        state.value = EngineState(EngineStatus.PLAYING, playGeneration = playGeneration)
    }

    fun tick(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun seekTo(positionMs: Long) { target = positionMs }
    override fun pause() = Unit
    override fun resume() = Unit
    override fun stop() = Unit
    override fun setVolume(volume: Float) = Unit
}
