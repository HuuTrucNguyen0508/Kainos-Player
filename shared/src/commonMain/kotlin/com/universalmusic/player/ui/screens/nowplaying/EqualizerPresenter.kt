package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.cache.HEARTED_AUDIO_CACHE_PROVIDER_PREFIX
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The library file playing now, the only kind of track with a per-track EQ; null for streams and cached downloads. */
internal fun equalizerLocation(now: NowPlayingState): String? {
    val source = now.resolved?.source ?: now.track?.sourceFor(ProviderId.LOCAL)
    if (source?.provider != ProviderId.LOCAL) return null
    if (source.providerTrackId.startsWith(HEARTED_AUDIO_CACHE_PROVIDER_PREFIX)) return null
    return (source.handle as? PlaybackHandle.Url)?.url
}

internal enum class EqMode {
    /** Neither analysed nor edited: the file plays flat. */
    NONE,
    AUTO,
    CUSTOM,
}

internal data class EqualizerUiState(
    /** What the sliders show and the player applies. */
    val curve: EqCurve,
    /** The analysed curve, drawn behind a custom one. */
    val auto: EqCurve?,
    val mode: EqMode,
)

internal fun equalizerUiState(eq: TrackEq?, dragging: EqCurve?): EqualizerUiState = EqualizerUiState(
    curve = dragging ?: eq?.applied ?: EqCurve.Flat,
    auto = eq?.auto,
    mode = when {
        dragging != null || eq?.custom != null -> EqMode.CUSTOM
        eq?.auto != null -> EqMode.AUTO
        else -> EqMode.NONE
    },
)

/**
 * One track's equalizer while its panel is open. A band change is heard at once ([preview]) and
 * saved once the sliders rest for [settleMs], or at once when a drag ends or the panel closes.
 * [save] runs in the app's scope, so a save started as the panel closes still lands.
 */
internal class EqualizerPresenter(
    private val location: String,
    observe: Flow<TrackEq?>,
    private val preview: (String, EqCurve) -> Unit,
    private val save: (String, EqCurve?) -> Job,
    private val scope: CoroutineScope,
    private val settleMs: Long = 400,
) {
    private class Draft(val curve: EqCurve, val saving: Boolean = false)
    private val draft = MutableStateFlow<Draft?>(null)
    private var pendingSave: Job? = null

    val state: StateFlow<EqualizerUiState> = combine(observe, draft) { eq, edit -> equalizerUiState(eq, edit?.curve) }
        .stateIn(scope, SharingStarted.Eagerly, equalizerUiState(null, null))

    fun setBand(band: Int, gainDb: Double) {
        val current = draft.value?.curve ?: state.value.curve
        val next = current.withBand(band, gainDb)
        if (next == current) return
        draft.value = Draft(next)
        preview(location, next)
        pendingSave?.cancel()
        pendingSave = scope.launch {
            delay(settleMs)
            settle()
        }
    }

    /** A drag ended or the panel closed: save what is shown now. */
    fun settle() {
        pendingSave?.cancel()
        val edit = draft.value?.takeUnless { it.saving } ?: return
        val saving = Draft(edit.curve, saving = true)
        draft.value = saving
        val write = save(location, saving.curve)
        scope.launch {
            write.join()
            draft.compareAndSet(saving, null)
        }
    }

    fun resetToAuto() {
        pendingSave?.cancel()
        draft.value = null
        save(location, null)
    }
}
