package com.universalmusic.player.ui.screens

import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class StationUiState(val spec: RadioSpec, val dials: RadioDials, val updating: Boolean)

internal class StationPresenter(
    private val station: StateFlow<RadioSpec?>,
    private val queue: StateFlow<PlaybackQueue>,
    private val setStationDials: (RadioDials) -> Unit,
    private val scope: CoroutineScope,
) {
    private data class Request(val id: String, val dials: RadioDials)
    private val pending = MutableStateFlow<Request?>(null)
    private var waiting: Job? = null

    private fun snapshot(spec: RadioSpec?, request: Request?): StationUiState? {
        spec ?: return null
        val change = request?.takeIf { it.id == spec.id }
        return StationUiState(spec, change?.dials ?: spec.dials, change != null)
    }

    val state = combine(station, pending, ::snapshot)
        .stateIn(scope, SharingStarted.Eagerly, snapshot(station.value, null))

    fun change(id: String, edit: (RadioDials) -> RadioDials) {
        val current = snapshot(station.value, pending.value) ?: return
        if (current.spec.id != id) return
        val dials = edit(current.dials)
        if (dials == current.dials) return
        waiting?.cancel()
        val before = queue.value.items.mapTo(mutableSetOf()) { it.id }
        pending.value = Request(id, dials)
        setStationDials(dials)
        waiting = scope.launch {
            // Dropping old suggestions or inserting a listener's song isn't a refill. A failed
            // batch may wait for the next track, so don't leave a permanent busy indicator.
            withTimeoutOrNull(30_000) {
                combine(station, queue) { spec, playback ->
                    spec == null || spec.id != id || (spec.dials == dials && (spec.dry || playback.upcoming.any {
                        it.id !in before && it.track.canonicalId in spec.reasons
                    }))
                }.first { it }
            }
            pending.value = null
        }
    }
}
