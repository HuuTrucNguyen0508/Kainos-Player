package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.folioPalette
import com.universalmusic.player.ui.theme.skinTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class EqualizerDialogTest {
    @Test fun changingTracksWhileOpenTargetsTheNewTrack() {
        val scheduler = TestCoroutineScheduler()
        val track = mutableStateOf("/first.flac")
        val edited = mutableListOf<String>()
        val scene = ImageComposeScene(900, 620, coroutineContext = StandardTestDispatcher(scheduler)) {
            KainosTheme(folioPalette(FolioTint.FOLIO, false), skinTokens(Skin.FOLIO)) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize())
                    EqualizerDialog(track.value, track.value, true, { flowOf(TrackEq(custom = EqCurve.Flat)) },
                        { location, _ -> edited += location }, { _, _ -> CompletableDeferred(Unit) }, {}, {})
                }
            }
        }
        try {
            fun render() = repeat(4) {
                scene.render(scheduler.currentTime * 1_000_000).close()
                scheduler.advanceTimeBy(16)
            }

            fun tapBand() {
                val band = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("31 hertz band")
                }.boundsInWindow
                val point = Offset(band.center.x, band.top + band.height / 4)
                scene.sendPointerEvent(PointerEventType.Move, point)
                scene.sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
                render()
            }

            render()
            tapBand()
            track.value = "/second.flac"
            render()
            tapBand()
            assertEquals(listOf("/first.flac", "/second.flac"), edited)
        } finally {
            scene.close()
        }
    }

    @Test fun leavingLocalPlaybackClosesTheEqualizerUntilItIsOpenedAgain() {
        val scheduler = TestCoroutineScheduler()
        val track = mutableStateOf<String?>("/first.flac")
        val scene = ImageComposeScene(900, 620, coroutineContext = StandardTestDispatcher(scheduler)) {
            KainosTheme(folioPalette(FolioTint.FOLIO, false), skinTokens(Skin.FOLIO)) {
                val location = track.value
                var open by rememberEqualizerOpenState(location != null)
                Box(Modifier.fillMaxSize()) {
                    Button(onClick = { open = true }, enabled = location != null) { Text("Open EQ") }
                    if (open && location != null) {
                        EqualizerDialog(location, location, true, { flowOf(null) }, { _, _ -> },
                            { _, _ -> CompletableDeferred(Unit) }, {}, { open = false })
                    }
                }
            }
        }
        try {
            fun render() = repeat(4) {
                scene.render(scheduler.currentTime * 1_000_000).close()
                scheduler.advanceTimeBy(16)
            }

            fun dialogVisible() = scene.nodes().any {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "Equalizer"
            }

            fun openDialog() {
                val button = scene.nodes().single { it.config.getOrNull(SemanticsActions.OnClick) != null }
                assertTrue(button.config[SemanticsActions.OnClick].action?.invoke() == true)
                render()
            }

            render()
            openDialog()
            assertTrue(dialogVisible())

            track.value = "/another.flac"
            render()
            assertTrue(dialogVisible())

            track.value = null
            render()
            assertFalse(dialogVisible())

            track.value = "/last.flac"
            render()
            assertFalse(dialogVisible())
            openDialog()
            assertTrue(dialogVisible())
        } finally {
            scene.close()
        }
    }

    @Test fun signedValuesFitAtPhoneWidth() = renderEditor(360, 640) {
        for (text in listOf("−10.5", "+10.5", "−11.5", "16k")) {
            assertFullyVisible(text)
        }
    }

    @Test fun allBandLabelsAndTheToggleFitInALandscapeWindow() = renderEditor(640, 360) {
        for (text in listOf("−10.5", "16k", "Use per-track EQ")) assertFullyVisible(text)
        val label = textNode("16k")
        val toggle = textNode("Use per-track EQ")
        assertTrue(toggle.boundsInWindow.bottom <= label.boundsInWindow.top ||
            label.boundsInWindow.bottom <= toggle.boundsInWindow.top, "The toggle must stay clear of the band labels")
    }

    private fun ImageComposeScene.assertFullyVisible(text: String) {
        val node = textNode(text)
        val layout = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout) == true)
        val result = layout.single()
        assertFalse(result.hasVisualOverflow, "$text is truncated at ${result.size}: width=${result.didOverflowWidth}, height=${result.didOverflowHeight}")
        assertEquals(result.size.height.toFloat(), node.boundsInWindow.height, 1f, "$text is clipped")
    }

    private fun ImageComposeScene.textNode(text: String): SemanticsNode = nodes().single {
        it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
    }

    private fun renderEditor(width: Int, height: Int, check: ImageComposeScene.() -> Unit) {
        val scheduler = TestCoroutineScheduler()
        val custom = EqCurve(listOf(-10.5, -12.0, -3.5, 3.5, 10.5, 11.5, 3.0, 0.0, -9.5, -11.5))
        val scene = ImageComposeScene(width, height, coroutineContext = StandardTestDispatcher(scheduler)) {
            KainosTheme(folioPalette(FolioTint.FOLIO, false), skinTokens(Skin.FOLIO)) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize())
                    EqualizerDialog("/track.flac", "Example local track", true, { flowOf(TrackEq(custom = custom)) },
                        { _, _ -> }, { _, _ -> CompletableDeferred(Unit) }, {}, {})
                }
            }
        }
        try {
            repeat(4) {
                scene.render(scheduler.currentTime * 1_000_000).close()
                scheduler.advanceTimeBy(16)
            }
            scene.check()
        } finally {
            scene.close()
        }
    }

    private fun ImageComposeScene.nodes(): List<SemanticsNode> = semanticsOwners.flatMap { owner ->
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        descendants(owner.rootSemanticsNode)
    }
}
