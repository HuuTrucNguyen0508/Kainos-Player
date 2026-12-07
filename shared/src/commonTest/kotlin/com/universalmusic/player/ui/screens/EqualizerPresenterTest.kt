package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.cache.HEARTED_AUDIO_CACHE_PROVIDER_PREFIX
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EqualizerPresenterTest {
    private val auto = EqCurve(listOf(2.0, 1.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.0, -3.0, -4.0))

    @Test
    fun onlyALibraryFileHasAnEqualizer() {
        fun playing(provider: ProviderId, id: String, handle: PlaybackHandle) = NowPlayingState(
            track = track("Song", "Artist", provider = provider).copy(
                sources = listOf(PlaybackSource(provider, id, isPlayable = true, handle = handle)),
            ),
        )
        assertEquals(
            "/music/a.flac",
            equalizerLocation(playing(ProviderId.LOCAL, "local:a", PlaybackHandle.Url("/music/a.flac"))),
        )
        assertNull(equalizerLocation(playing(ProviderId.LOCAL, "${HEARTED_AUDIO_CACHE_PROVIDER_PREFIX}x", PlaybackHandle.Url("/cache/x.m4a"))))
        assertNull(equalizerLocation(playing(ProviderId.SPOTIFY, "s", PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "s"))))
        assertNull(equalizerLocation(NowPlayingState()))
    }

    @Test
    fun theStateSaysWhetherTheCurveIsAnalysedOrTheOwners() {
        assertEquals(EqMode.NONE, equalizerUiState(null, null).mode)
        assertEquals(EqCurve.Flat, equalizerUiState(null, null).curve)
        assertEquals(EqMode.NONE, equalizerUiState(TrackEq(null, null, 5L), null).mode)
        val analysed = equalizerUiState(TrackEq(auto, null, null), null)
        assertEquals(EqMode.AUTO, analysed.mode)
        assertEquals(auto, analysed.curve)
        val mine = auto.withBand(0, 6.0)
        val edited = equalizerUiState(TrackEq(auto, mine, 9L), null)
        assertEquals(EqMode.CUSTOM, edited.mode)
        assertEquals(mine, edited.curve)
        assertEquals(auto, edited.auto)
        assertEquals("Per-track EQ is off, so every file plays flat.", equalizerStatusLine(EqMode.CUSTOM, enabled = false))
        assertEquals("+1.5", formatEqGain(1.5))
        assertEquals("−6", formatEqGain(-6.0))
        assertEquals("0", formatEqGain(0.0))
    }

    @Test
    fun dragsAreHeardAtOnceAndSavedOnceTheyRest() = runTest {
        val stored = MutableStateFlow<TrackEq?>(TrackEq(auto, null, null))
        val previews = mutableListOf<EqCurve>()
        val saves = mutableListOf<EqCurve?>()
        val presenter = EqualizerPresenter(
            location = "/music/a.flac",
            observe = stored,
            preview = { _, curve -> previews += curve },
            save = { _, curve -> saves += curve; CompletableDeferred(Unit) },
            scope = backgroundScope,
            settleMs = 400,
        )
        runCurrent()
        presenter.setBand(0, 4.0)
        advanceTimeBy(200)
        presenter.setBand(0, 5.0)
        advanceTimeBy(300)
        assertEquals(2, previews.size)
        assertEquals(emptyList(), saves, "the sliders have not rested yet")
        runCurrent()
        assertEquals(EqMode.CUSTOM, presenter.state.value.mode)
        assertEquals(5.0, presenter.state.value.curve.gainsDb[0])
        advanceTimeBy(101)
        assertEquals(listOf<EqCurve?>(auto.withBand(0, 5.0)), saves)
    }

    @Test
    fun closingThePanelSavesTheDragAndResetReturnsToAuto() = runTest {
        val stored = MutableStateFlow<TrackEq?>(TrackEq(auto, auto.withBand(9, 3.0), 7L))
        val saves = mutableListOf<EqCurve?>()
        val presenter = EqualizerPresenter("/music/a.flac", stored, { _, _ -> }, { _, curve -> saves += curve; CompletableDeferred(Unit) }, backgroundScope)
        runCurrent()
        presenter.setBand(3, -2.0)
        presenter.settle()
        assertEquals(listOf<EqCurve?>(auto.withBand(9, 3.0).withBand(3, -2.0)), saves)
        advanceTimeBy(1_000)
        assertEquals(1, saves.size, "a settled drag is saved once")
        presenter.resetToAuto()
        assertEquals(listOf(auto.withBand(9, 3.0).withBand(3, -2.0), null), saves)
    }
    @Test
    fun aSlowSaveKeepsTheVisibleCurveAsTheStartingPointForTheNextEdit() = runTest {
        val stored = MutableStateFlow<TrackEq?>(TrackEq(auto))
        val previews = mutableListOf<EqCurve>()
        val firstWrite = CompletableDeferred<Unit>()
        val presenter = EqualizerPresenter(
            "/music/a.flac", stored, { _, curve -> previews += curve }, { _, _ -> firstWrite }, backgroundScope,
        )
        runCurrent()
        presenter.setBand(0, 5.0)
        presenter.settle()
        runCurrent()
        assertEquals(5.0, presenter.state.value.curve.gainsDb[0])

        presenter.setBand(1, -3.0)
        stored.value = TrackEq(auto, auto.withBand(0, 5.0), 8)
        firstWrite.complete(Unit)
        runCurrent()
        val latest = auto.withBand(0, 5.0).withBand(1, -3.0)
        assertEquals(latest, previews.last())
        assertEquals(latest, presenter.state.value.curve)
    }
}
