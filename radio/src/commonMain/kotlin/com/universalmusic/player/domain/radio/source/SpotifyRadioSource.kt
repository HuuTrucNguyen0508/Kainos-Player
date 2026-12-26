package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.data.library.PersistedTrack
import com.universalmusic.player.data.library.toDomain
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spotify's own radio for a song, read through the playback receiver. Every song of it costs a
 * metadata request on the account the listener plays with, so it reads few of them, for one seed at
 * a time. [finder] finds the copy of a seed from elsewhere and tells whether Spotify can be asked.
 */
class SpotifyRadioSource(
    private val lookups: RadioLookups,
    private val finder: SpotifyTrackFinder,
    private val radio: suspend (seed: Track, exclude: Set<String>, limit: Int) -> List<Track>,
) : RadioSource {
    private val turn = Mutex()

    override val lane = RadioLane.SPOTIFY

    override suspend fun similarTo(seed: Track): List<RadioCandidate> {
        finder.requireAvailable()
        val copy = seed.takeIf { it.sourceFor(ProviderId.SPOTIFY) != null } ?: finder.find(AskedSong.of(seed)) ?: return emptyList()
        val trackId = copy.sourceFor(ProviderId.SPOTIFY)?.providerTrackId ?: return emptyList()
        return lookups.rememberedNeighbours("spotify-radio:$trackId", PersistedTrack.serializer()) {
            turn.withLock { radio(copy, setOf("spotify:$trackId"), TRACKS_PER_SEED) }
                .map { it.toPersisted(lookups.clock()) }
        }.map { stored ->
            val track = stored.toDomain()
            RadioCandidate(track.title, track.artists.map { it.name }, track.durationMs, track.isrc, track)
        }
    }

    private companion object {
        const val TRACKS_PER_SEED = 12
    }
}
