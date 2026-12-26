package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioSource
import com.universalmusic.player.platform.PlaybackTrace
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * What ListenBrainz listeners play in the same sitting as the seed, topped up with its artist radio
 * when they say too little. Each step is remembered on its own, so a lane cut off by its deadline
 * continues from there next time.
 */
class ListenBrainzSource(private val lookups: RadioLookups) : RadioSource {
    override val lane = RadioLane.LISTENBRAINZ

    override suspend fun similarTo(seed: Track): List<RadioCandidate> {
        val song = AskedSong.of(seed)
        // The search takes names only, never an ISRC.
        if (song.readings.isEmpty()) return emptyList()
        val cluster = lookups.remembered("lb-recordings:${song.cacheKey}", ListSerializer(String.serializer())) {
            recordingsOf(song).ifEmpty { null }
        } ?: return emptyList()

        val similar = lookups.rememberedNeighbours("lb-similar:${cluster.sorted().joinToString(",")}", KnownSong.serializer()) {
            similarRecordings(cluster)
        }
        val more = if (similar.size >= ENOUGH) emptyList() else artistRadio(cluster.first(), required = similar.isEmpty())
        return (similar + more).distinctBy { RecordingMatch.key(RecordingFacts(it.title, it.artists.first())) ?: it }
            .map { it.toCandidate() }
    }

    /**
     * MusicBrainz lists one recording under several ids and listeners are spread over them, so all
     * that carry the name are asked together. The search gives no lengths to narrow them down by.
     */
    private suspend fun recordingsOf(song: AskedSong): List<String> {
        for (reading in song.readings) {
            val ids = lookups.get(LABS, "/recording-search/json", mapOf("query" to reading.searchText))
                .itemsOrThrow(LABS)
                .filter { RecordingMatch.compare(reading, it.facts()) != RecordingVerdict.DIFFERENT }
                .mapNotNull { it["recording_mbid"].text }
                .distinct()
            if (ids.isNotEmpty()) return ids.take(MAX_CLUSTER)
        }
        return emptyList()
    }

    private suspend fun similarRecordings(cluster: List<String>): List<KnownSong> {
        val body = buildJsonArray {
            addJsonObject {
                putJsonArray("recording_mbids") { cluster.forEach { add(it) } }
                put("algorithm", ALGORITHM)
            }
        }
        return lookups.post(LABS, "/similar-recordings/json", body).itemsOrThrow(LABS)
            .sortedByDescending { it["score"].number ?: 0 }
            .distinctBy { it["recording_mbid"].text }
            .filter { it["recording_mbid"].text !in cluster }
            .mapNotNull(::songOf)
            .take(MAX_SIMILAR)
    }

    /** A failure here costs the top-up, not the songs already found, unless there are none. */
    private suspend fun artistRadio(recording: String, required: Boolean): List<KnownSong> = try {
        val artist = lookups.remembered("lb-artist:$recording", String.serializer()) {
            namesOf(listOf(recording)).firstNotNullOfOrNull { it["artist_credit_mbids"].items.firstOrNull().text }
        }
        if (artist == null) {
            emptyList()
        } else {
            lookups.rememberedNeighbours("lb-artist-radio:$artist", KnownSong.serializer()) { radioOf(artist) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (required) throw failure
        PlaybackTrace.log(RadioLookups.TAG, "ListenBrainz artist radio left out: ${failure.message}")
        emptyList()
    }

    private suspend fun radioOf(artist: String): List<KnownSong> {
        val answer = lookups.get(RadioHost.LISTENBRAINZ, "/1/lb-radio/artist/$artist", ARTIST_RADIO) as? JsonObject
            ?: throw RadioLookupException("LISTENBRAINZ answered in an unknown form")
        // Grouped by artist in no useful order: one song of each in turn, most played first.
        val rounds = answer.values.map { songs -> songs.items.sortedByDescending(::listens) }
        val ids = (0 until (rounds.maxOfOrNull { it.size } ?: 0)).flatMap { round ->
            rounds.mapNotNull { it.getOrNull(round) }.sortedByDescending(::listens)
        }.mapNotNull { it["recording_mbid"].text }.distinct()
        if (ids.isEmpty()) return emptyList()
        val names = namesOf(ids)
        // The lookup answers with the id it was asked about, or with the one it was merged into.
        val byId = names.associateBy { it["original_recording_mbid"].text } + names.associateBy { it["recording_mbid"].text }
        return ids.mapNotNull { byId[it]?.let(::songOf) }
    }

    private suspend fun namesOf(recordings: List<String>): List<JsonElement> {
        val body = buildJsonArray { recordings.forEach { addJsonObject { put("recording_mbid", it) } } }
        return lookups.post(LABS, "/recording-mbid-lookup/json", body).itemsOrThrow(LABS)
    }

    private fun listens(entry: JsonElement): Long = entry["total_listen_count"].number ?: 0

    private fun JsonElement.facts() = RecordingFacts(
        title = this["recording_name"].text.orEmpty(),
        artist = this["artist_credit_name"].text.orEmpty(),
        durationMs = this["length"].number?.takeIf { it > 0 },
    )

    private fun songOf(entry: JsonElement): KnownSong? {
        val facts = entry.facts()
        if (facts.title.isEmpty() || facts.artist.isEmpty()) return null
        return KnownSong(facts.title, listOf(facts.artist), facts.durationMs)
    }

    private companion object {
        val LABS = RadioHost.LISTENBRAINZ_LABS
        const val ALGORITHM =
            "session_based_days_7500_session_300_contribution_5_threshold_15_limit_50_skip_30"
        const val MAX_CLUSTER = 10
        const val MAX_SIMILAR = 50

        /** Fewer similar recordings than this do not carry a station. */
        const val ENOUGH = 20
        val ARTIST_RADIO = mapOf(
            "mode" to "easy",
            "max_similar_artists" to 10,
            "max_recordings_per_artist" to 5,
            "pop_begin" to 0,
            "pop_end" to 100,
        )
    }
}
