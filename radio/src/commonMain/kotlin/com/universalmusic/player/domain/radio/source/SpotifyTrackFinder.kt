package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.data.library.PersistedTrack
import com.universalmusic.player.data.library.toDomain
import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.recordingFacts
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.rateLimitCause
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioTrackFinder
import io.ktor.client.plugins.ResponseException
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

/**
 * Finds Spotify's copy of a song. ListenBrainz names it first, so Spotify is asked for one track by
 * id instead of being searched: its Web API search is quick to rate limit and shared with the
 * listener's own searches. [search] is the last resort, and one rate limit closes it for a while.
 */
class SpotifyTrackFinder(
    private val lookups: RadioLookups,
    /** False while signed out or unreachable: every call then throws, as it could not ask. */
    private val isAvailable: () -> Boolean,
    /** Null for an id Spotify no longer has; throws when it could not ask. */
    private val getTrack: suspend (id: String) -> Track?,
    private val search: suspend (query: String) -> List<Track>,
) : RadioTrackFinder {
    @Volatile
    private var searchClosedUntilMs = 0L

    override suspend fun find(candidate: RadioCandidate): Track? =
        candidate.track?.takeIf { it.isPlayableOnSpotify } ?: find(AskedSong.of(candidate))

    internal suspend fun find(song: AskedSong): Track? {
        if (!song.isAskable) return null
        requireAvailable()
        return lookups.remembered("spotify-song:${song.cacheKey}", PersistedTrack.serializer()) {
            locate(song)?.toPersisted(lookups.clock())
        }?.toDomain()
    }

    internal fun requireAvailable() {
        if (!isAvailable()) throw RadioLookupException("Spotify is not available")
    }

    private suspend fun locate(song: AskedSong): Track? {
        var unanswered: Exception? = null
        for (id in mappedIds(song)) {
            try {
                val track = askSpotify { getTrack(id) }
                if (track != null && song.accepts(track)) return track
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (isRateLimit(failure)) throw failure
                unanswered = failure
            }
        }
        if (lookups.clock() < searchClosedUntilMs) throw RadioLookupException("Spotify search rests after a rate limit")
        askSpotify { search(searchQuery(song)) }.firstOrNull { song.accepts(it) }?.let { return it }
        // The copy may be the one Spotify did not answer for, so this is not a "not found".
        unanswered?.let { throw it }
        return null
    }

    private fun AskedSong.accepts(track: Track): Boolean =
        track.isPlayableOnSpotify && track.recordingFacts()?.let(::isSameAs) == true

    /** Empty when ListenBrainz knows none or does not answer: the search can still tell. */
    private suspend fun mappedIds(song: AskedSong): List<String> = try {
        lookups.remembered("labs-spotify:${song.cacheKey}", ListSerializer(String.serializer())) {
            song.readings.firstNotNullOfOrNull { mapped(it).ifEmpty { null } }
        }.orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RadioLookupException) {
        emptyList()
    }

    private suspend fun mapped(reading: RecordingFacts): List<String> {
        val body = buildJsonArray {
            addJsonObject {
                put("artist_name", reading.searchArtist)
                put("release_name", "")
                put("track_name", reading.searchTitle)
            }
        }
        val host = RadioHost.LISTENBRAINZ_LABS
        return lookups.post(host, "/spotify-id-from-metadata/json", body).itemsOrThrow(host)
            .flatMap { it["spotify_track_ids"].items }
            .mapNotNull { it.text }
            .filter { id -> id.all { it.isLetterOrDigit() } }
            .take(MAX_IDS)
    }

    private fun searchQuery(song: AskedSong): String {
        if (song.isrc != null) return "isrc:${song.isrc}"
        val reading = song.readings.first()
        fun quoted(text: String) = "\"${text.replace("\"", "")}\""
        return "track:${quoted(reading.searchTitle)} artist:${quoted(reading.searchArtist)}"
    }

    private suspend fun <T> askSpotify(ask: suspend () -> T): T = try {
        ask()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (isRateLimit(failure)) {
            val restMs = maxOf(SEARCH_REST_MS, failure.rateLimitCause()?.retryAfterMs ?: 0)
            searchClosedUntilMs = maxOf(searchClosedUntilMs, lookups.clock() + restMs)
        }
        throw failure
    }

    private fun isRateLimit(failure: Throwable): Boolean =
        failure.rateLimitCause() != null || (failure as? ResponseException)?.response?.status?.value == 429

    private companion object {
        /** The mapping lists every release of a song; its first few cover the usual lengths. */
        const val MAX_IDS = 3
        const val SEARCH_REST_MS = 10 * 60 * 1_000L
    }
}

private val Track.isPlayableOnSpotify: Boolean get() = sourceFor(ProviderId.SPOTIFY)?.isPlayable == true
