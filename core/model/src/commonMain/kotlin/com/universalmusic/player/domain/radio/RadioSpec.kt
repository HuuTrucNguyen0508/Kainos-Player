package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.library.PersistedTrack
import kotlinx.serialization.Serializable

/** How much of a station the listener already knows. Independent of [RadioDistance]. */
@Serializable
enum class RadioFamiliarity { MINE, MIXED, NEW }

/** How far a station may stray from its seeds. */
@Serializable
enum class RadioDistance { CLOSE, BALANCED, FAR }

@Serializable
data class RadioDials(
    val familiarity: RadioFamiliarity = RadioFamiliarity.MIXED,
    val distance: RadioDistance = RadioDistance.BALANCED,
)

/** Who suggested a song. One song can come from several lanes, which is what ranks it high. */
@Serializable
enum class RadioLane { SPOTIFY, YOUTUBE, DEEZER, LISTENBRAINZ, SOUND, LIBRARY }

/**
 * Why one song is on the station. [path] names what a quick skip counts against: the suggestion
 * route (`"LANE|seed canonical id"`), never the artist, so skipping one song does not ban its singer.
 */
@Serializable
data class RadioReason(
    val lanes: Set<RadioLane>,
    /** Title of the seed this song was suggested for. */
    val seedTitle: String,
    val seedId: String,
    /** Set when the listener already has the song: a local file, a like or a play. */
    val known: Boolean = false,
) {
    val paths: List<String> get() = lanes.map { "${it.name}|$seedId" }
}

/** What the listener's reactions did to the station so far. */
@Serializable
data class RadioSteering(
    /** Hearted or finished station songs, newest last; they seed later batches beside the originals. */
    val liked: List<PersistedTrack> = emptyList(),
    /** Suggestion route to its weight factor; 1 is neutral and absent. */
    val pathWeights: Map<String, Double> = emptyMap(),
)

/**
 * A station as the saved session keeps it: enough to rebuild the same radio after a restart.
 * [seeds] is never empty. Holds metadata only, never stream URLs.
 */
@Serializable
data class RadioSpec(
    val id: String,
    val title: String,
    val seeds: List<PersistedTrack>,
    val dials: RadioDials = RadioDials(),
    val steering: RadioSteering = RadioSteering(),
    /** Reason per queued song by canonical id, newest [MAX_REASONS]. */
    val reasons: Map<String, RadioReason> = emptyMap(),
    /** Songs this station already queued, as recording keys, newest [MAX_PLAYED], so none comes back. */
    val played: List<String> = emptyList(),
) {
    companion object {
        const val MAX_REASONS = 60
        const val MAX_PLAYED = 500
        const val MAX_SEEDS = 5
        const val MAX_LIKED = 5
    }
}
