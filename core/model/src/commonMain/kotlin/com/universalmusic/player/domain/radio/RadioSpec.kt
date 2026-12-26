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

/** One route a suggestion came by: [lane] offered the song for the seed with canonical id [seedId]. */
@Serializable
data class RadioPath(val lane: RadioLane, val seedId: String) {
    /** Key in [RadioSteering.pathWeights]. */
    val key: String get() = "${lane.name}|$seedId"
}

/**
 * Why one song is on the station. A quick skip counts against [paths], the routes that really
 * suggested it, never the artist, so skipping one song does not ban its singer.
 */
@Serializable
data class RadioReason(
    /** Strongest first. Two lanes may have suggested the song for two different seeds. */
    val paths: List<RadioPath>,
    /** Title of the seed of the strongest path. */
    val seedTitle: String,
    /** Set when the listener already has the song: a local file, a like or a play. */
    val known: Boolean = false,
) {
    val lanes: Set<RadioLane> get() = paths.mapTo(linkedSetOf()) { it.lane }
}

/** What the listener's reactions did to the station so far. */
@Serializable
data class RadioSteering(
    /** Hearted station songs, newest last; they seed later batches beside the originals. */
    val liked: List<PersistedTrack> = emptyList(),
    /** [RadioPath.key] to its weight factor; 1 is neutral and absent. */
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
    /**
     * Queue entry ids the station appended and nobody has played or moved, so a dial change after a
     * restart still knows which entries are its own. Filled in by the session when it saves the spec.
     */
    val queued: List<String> = emptyList(),
    /** The current entry was over when nothing followed it yet: Play goes on instead of replaying it. */
    val awaiting: Boolean = false,
    /** The last station song heard to its end; the station goes on from it when its seeds run dry. */
    val lastFinished: PersistedTrack? = null,
    /** The last batch found nothing the familiarity dial lets through; another setting may. */
    val dry: Boolean = false,
) {
    companion object {
        const val MAX_REASONS = 60
        const val MAX_PLAYED = 500
        const val MAX_SEEDS = 5
        const val MAX_LIKED = 5
    }
}
