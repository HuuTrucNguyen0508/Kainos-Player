package com.universalmusic.player.ui.screens

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.universalmusic.player.data.settings.FolioTint
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import com.universalmusic.player.ui.theme.KainosTheme
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.folioPalette
import com.universalmusic.player.ui.theme.skinTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class)
class EqualizerDialogTest {
    @Test fun changingTracksWhileOpenTargetsTheNewTrack() {
        val scheduler = TestCoroutineScheduler()
        val track = mutableStateOf("/first.flac")
        val edited = mutableListOf<String>()
        val scene = ImageComposeScene(900, 620, coroutineContext = StandardTestDispatcher(scheduler)) {
            KainosTheme(folioPalette(FolioTint.FOLIO, false), skinTokens(Skin.FOLIO)) {
                Surface {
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

    private fun ImageComposeScene.nodes(): List<SemanticsNode> = semanticsOwners.flatMap { owner ->
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        descendants(owner.rootSemanticsNode)
    }
}
