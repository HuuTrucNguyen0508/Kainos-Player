package com.universalmusic.player.app

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.history.PlayHistory
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.domain.radio.LibrarySource
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLibrary
import com.universalmusic.player.domain.radio.RadioSource
import com.universalmusic.player.domain.radio.RadioSpec
import com.universalmusic.player.domain.radio.RadioTrackFinder
import com.universalmusic.player.domain.radio.SoundSource
import com.universalmusic.player.domain.radio.UniversalRadio
import com.universalmusic.player.domain.radio.newStation
import com.universalmusic.player.domain.radio.quickSkips
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.concurrent.Volatile

/**
 * Builds Universal Radio stations and passes the listener's reactions on to the one that is
 * continuing the queue. The player owns which station that is; this only remembers the object
 * behind it, so a reaction to a queue that has since been replaced reaches nothing.
 */
internal class RadioStations(
    private val online: List<RadioSource>,
    private val finders: List<RadioTrackFinder>,
    private val library: suspend () -> RadioLibrary,
    private val forcedProvider: () -> ProviderId?,
    private val clock: () -> Long,
    private val player: () -> PlayerSession,
) {
    @Volatile
    private var latest: UniversalRadio? = null

    private val _nothingFound = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** Titles of stations that ended without a single song, which the queue alone would not show. */
    val nothingFound: SharedFlow<String> = _nothingFound.asSharedFlow()

    private val live: UniversalRadio?
        get() = latest?.takeIf { it.station.id == player().station.value?.id }

    /** The station [spec] describes, new or restored from the saved session. */
    fun build(spec: RadioSpec): UniversalRadio = UniversalRadio(
        spec = spec,
        sources = online + LibrarySource(library) + SoundSource(library),
        finders = finders,
        library = library,
        clock = clock,
        forcedProvider = forcedProvider,
        onNothingFound = { ended -> if (latest?.station?.id == ended.id) _nothingFound.tryEmit(ended.title) },
    ).also { latest = it }

    /**
     * Plays the first of [seeds] and continues with a station about all of them. A song that is
     * already playing goes on where it is. False when none of them can play.
     */
    fun start(seeds: List<Track>, title: String?): Boolean {
        val playable = seeds.filter { track -> track.sources.any { it.isPlayable } }
        val first = playable.firstOrNull() ?: return false
        player().playStation(first, build(newStation(playable, clock(), title = title)))
        return true
    }

    fun setDials(dials: RadioDials) {
        val station = live ?: return
        if (station.station.dials == dials) return
        station.setDials(dials)
        player().refreshStation(station.station.id)
    }

    fun onListenEnded(event: PlayEvent) {
        val station = live ?: return
        val before = station.station
        when {
            station.steer(event) -> player().refreshStation(before.id)
            station.station != before -> player().stationChanged()
        }
    }

    /** Only for a heart tapped on this device; one that arrives by Home sync is no reaction to the station. */
    fun onHeartTapped(track: Track) {
        val station = live ?: return
        val before = station.station
        station.heart(track)
        if (station.station != before) player().stationChanged()
    }
}

/**
 * A lane that only exists with an account. Without one it truly has nothing, so it answers empty
 * and a station can still end; asking and failing would keep every such station waiting for it.
 */
internal class AccountRadioSource(private val source: RadioSource, private val signedIn: () -> Boolean) : RadioSource {
    override val lane: RadioLane get() = source.lane
    override suspend fun similarTo(seed: Track): List<RadioCandidate> =
        if (signedIn()) source.similarTo(seed) else emptyList()
}

internal class AccountTrackFinder(private val finder: RadioTrackFinder, private val signedIn: () -> Boolean) : RadioTrackFinder {
    override suspend fun find(candidate: RadioCandidate): Track? = if (signedIn()) finder.find(candidate) else null
}

/**
 * The listener's music as a station reads it before every batch. Rebuilt only when one of its
 * parts changed: a library of thousands of songs hardly ever does between two batches.
 */
internal class RadioLibraryView(
    private val local: () -> List<Track>,
    private val remembered: () -> List<Track>,
    private val spotifyLiked: () -> List<Track>,
    private val favorites: () -> Set<String>,
    private val history: suspend () -> PlayHistory,
    private val listens: suspend () -> ListenLog,
    /** Changes identity whenever an analysis arrives; those also carry the files' ISRCs. */
    private val analyses: () -> Any,
    private val isrcOf: (Track) -> String?,
    private val featuresOf: (Track) -> TrackFeatures?,
) {
    private class Built(val parts: List<Any>, val library: RadioLibrary)

    @Volatile
    private var built: Built? = null

    suspend fun read(): RadioLibrary {
        val local = local()
        val remembered = remembered()
        val liked = spotifyLiked()
        val hearted = favorites()
        val plays = history()
        val parts = listOf(local, remembered, liked, hearted, plays, analyses())
        built?.takeIf { it.parts.indices.all { i -> it.parts[i] === parts[i] } }?.let { return it.library }
        val log = listens()
        val played = log.listens.filter { it.counted }.mapTo(hashSetOf()) { it.canonicalId }
        val library = RadioLibrary(
            local = local.map(::withIsrc),
            known = (liked + remembered.filter { it.canonicalId in hearted } + log.tracks.filter { it.canonicalId in played })
                .filterNot { DuplicateTracks.origin(it) == DuplicateTracks.Origin.LOCAL }
                .distinctBy { it.canonicalId },
            favorites = hearted,
            lastPlayedAtMs = plays.lastPlayedAtMs,
            quickSkips = log.quickSkips(::withIsrc),
            features = featuresOf,
        )
        built = Built(parts, library)
        return library
    }

    /** Android cannot read a file's ISRC tag; the PC's analysis brings it. */
    fun withIsrc(track: Track): Track {
        if (track.isrc != null) return track
        return isrcOf(track)?.let { track.copy(isrc = it) } ?: track
    }
}
