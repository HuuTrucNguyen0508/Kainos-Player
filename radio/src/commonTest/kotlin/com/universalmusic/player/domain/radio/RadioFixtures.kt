package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.Track
import kotlin.random.Random

internal const val NOW = 1_800_000_000_000L
internal const val LENGTH = 200_000L

internal fun song(
    id: String,
    title: String,
    artist: String?,
    durationMs: Long? = LENGTH,
    genre: String? = null,
    isrc: String? = null,
    streamUrl: String? = null,
): Track {
    val provider = when {
        id.startsWith("spotify:") -> ProviderId.SPOTIFY
        id.startsWith("yt:") -> ProviderId.YOUTUBE_MUSIC
        else -> ProviderId.LOCAL
    }
    val handle = if (provider == ProviderId.LOCAL) PlaybackHandle.Url("file:/$id") else PlaybackHandle.ProviderPlayback(provider, id)
    return Track(
        canonicalId = id,
        title = title,
        artists = listOfNotNull(artist?.let { ArtistRef("artist:$it", it) }),
        durationMs = durationMs,
        isrc = isrc,
        genre = genre,
        sources = listOf(PlaybackSource(provider, id, streamUrl = streamUrl, isPlayable = true, handle = handle)),
    )
}

internal fun suggested(title: String, artist: String, durationMs: Long? = LENGTH, isrc: String? = null, track: Track? = null) =
    RadioCandidate(title, listOf(artist), durationMs, isrc, track)

/** Songs named after [prefix], each by its own artist. */
internal fun suggestions(prefix: String, count: Int) = (1..count).map { suggested("$prefix song $it", "$prefix artist $it") }

internal class Lane(override val lane: RadioLane, private val answer: suspend (Track) -> List<RadioCandidate>) : RadioSource {
    val asked = mutableListOf<String>()

    override suspend fun similarTo(seed: Track): List<RadioCandidate> {
        asked += seed.canonicalId
        return answer(seed)
    }
}

/** Has everything it is asked for. */
internal class Shop(private val prefix: String = "spotify:", private val stock: suspend (RadioCandidate) -> Boolean = { true }) : RadioTrackFinder {
    var calls = 0

    override suspend fun find(candidate: RadioCandidate): Track? {
        calls++
        return if (stock(candidate)) song(prefix + candidate.title, candidate.title, candidate.artists.first(), candidate.durationMs) else null
    }
}

internal fun libraryOf(
    local: List<Track> = emptyList(),
    known: List<Track> = emptyList(),
    lastPlayedAtMs: Map<String, Long> = emptyMap(),
    features: Map<String, TrackFeatures> = emptyMap(),
) = RadioLibrary(local, known, emptySet(), lastPlayedAtMs) { features[it.canonicalId] }

internal fun sound(level: Double, bpm: Double? = 120.0, confidence: Double = 1.0) = TrackFeatures(
    bpm = bpm, bpmConfidence = confidence, energyDb = -14 + level, dynamicsDb = 8 + level, onsetRate = 3 + level,
    bands = List(10) { if (it % 2 == 0) level else -level }, waveform = Waveform.of(List(Waveform.BARS) { 128 }),
)

internal val seedSong = song("spotify:seed", "Seed Song", "Seed Artist")

internal fun stationOf(vararg seeds: Track, dials: RadioDials = RadioDials()) = newStation(seeds.toList(), NOW, dials)

internal fun radio(
    spec: RadioSpec = stationOf(seedSong),
    sources: List<RadioSource>,
    finders: List<RadioTrackFinder> = listOf(Shop()),
    library: RadioLibrary = RadioLibrary.EMPTY,
    random: Random = Random(7),
    forced: ProviderId? = null,
    clock: () -> Long = { NOW },
) = UniversalRadio(spec, sources, finders, { library }, clock, random, trace = {}, forcedProvider = { forced })

internal fun queueOf(tracks: List<Track>, currentIndex: Int = 0) =
    PlaybackQueue(tracks.mapIndexed { index, track -> QueueItem("item-$index", track) }, currentIndex)

internal fun queueOf(vararg tracks: Track) = queueOf(tracks.toList())

internal fun finished(track: Track) = PlayEvent(track, NOW, LENGTH, completed = true)

internal fun skipped(track: Track, afterMs: Long = 8_000) = PlayEvent(track, NOW, afterMs, completed = false, EndReason.SKIPPED)
