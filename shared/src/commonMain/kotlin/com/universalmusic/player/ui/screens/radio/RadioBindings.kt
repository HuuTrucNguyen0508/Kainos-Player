package com.universalmusic.player.ui.screens

import androidx.compose.runtime.staticCompositionLocalOf
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.domain.history.ListeningSitting
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioReason
import com.universalmusic.player.domain.radio.RadioSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Supply once beside LocalTextInputFocus. The station itself changes independently of these bindings. */
internal class RadioBindings(
    val station: StateFlow<RadioSpec?>,
    val startStation: (List<Track>, String?) -> Boolean,
    val setStationDials: (RadioDials) -> Unit,
    val waveformOf: (String) -> Flow<Waveform?>,
    val listeningSittings: suspend () -> List<ListeningSitting>,
    val loadPaused: (List<Track>) -> Unit,
    /** Outlives Home, so coming back to it finds the Rewind row in place instead of pushed in a moment later. */
    val rewind: RewindPresenter? = null,
)

internal val LocalRadioBindings = staticCompositionLocalOf<RadioBindings?> { null }

/** Include both ends, preserving the collection's order. Repeats don't spend extra seed slots. */
internal fun stationSeeds(tracks: List<Track>): List<Track> {
    val songs = tracks.filter { track -> track.sources.any { it.isPlayable } }.distinctBy { it.canonicalId }
    val count = RadioSpec.MAX_SEEDS
    return if (songs.size <= count) songs else List(count) { songs[it * songs.lastIndex / (count - 1)] }
}

// Reasons are keyed by recording, whereas a listener can put a second copy of a station
// pick in Queue. Suppress ambiguous explanations rather than crediting that manual entry.
internal fun RadioSpec.reasonsIn(queue: PlaybackQueue): Map<String, RadioReason> {
    if (reasons.isEmpty()) return reasons
    val seen = mutableSetOf<String>()
    val duplicates = mutableSetOf<String>()
    for (item in queue.items) {
        val id = item.track.canonicalId
        if (id in reasons && !seen.add(id)) duplicates += id
    }
    return if (duplicates.isEmpty()) reasons else reasons - duplicates
}

internal fun RadioReason.line(compact: Boolean = false): String {
    val seed = seedTitle.trim().ifBlank { "your picks" }
    val providers = buildList {
        if (RadioLane.SPOTIFY in lanes) add("Spotify")
        if (RadioLane.YOUTUBE in lanes) add("YouTube")
        if (RadioLane.DEEZER in lanes) add("Deezer")
        if (RadioLane.LISTENBRAINZ in lanes) add("ListenBrainz")
    }
    return when {
        RadioLane.LIBRARY in lanes -> "Like $seed, from your library"
        compact && providers.size >= 2 -> "Like $seed, on ${providers[0]} & ${providers[1]}"
        providers.isNotEmpty() -> "Like $seed, on ${providers.take(2).joinToString(" and ")} radio"
        RadioLane.SOUND in lanes -> "Sounds like $seed"
        else -> "Like $seed"
    }
}
