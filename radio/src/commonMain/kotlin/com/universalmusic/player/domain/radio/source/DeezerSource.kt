package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioSource
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement

/**
 * Deezer's artist radio. The song is only used to find its artist, so an answer says who sounds
 * alike, not which song does.
 */
class DeezerSource(private val lookups: RadioLookups) : RadioSource {
    override val lane = RadioLane.DEEZER

    override suspend fun similarTo(seed: Track): List<RadioCandidate> {
        val song = AskedSong.of(seed)
        if (!song.isAskable) return emptyList()
        val artistId = lookups.remembered("deezer-artist:${song.cacheKey}", Long.serializer()) { artistOf(song) }
            ?: return emptyList()
        return lookups.rememberedNeighbours("deezer-radio:$artistId", KnownSong.serializer()) {
            ask("/artist/$artistId/radio", mapOf("limit" to RADIO_LIMIT))["data"].items.mapNotNull(::songOf)
        }.map { it.toCandidate() }
    }

    private suspend fun artistOf(song: AskedSong): Long? {
        // Stores reuse codes now and then, so even a hit by ISRC is checked.
        val byCode = song.isrc?.let { ask("/track/isrc:$it") }?.takeIf { song.isSameAs(it.facts()) }
        if (byCode != null) return byCode["artist"]["id"].number
        for (search in song.searches) {
            val listed = ask("/search", mapOf("q" to search, "limit" to SEARCH_LIMIT))["data"].items
            val found = song.identify(listed, { listOf(it.facts().artist) }) { it.facts() }
            if (found != null) return found["artist"]["id"].number
        }
        return null
    }

    /** Deezer reports every failure as HTTP 200 with an `error`; null when it means "no such thing". */
    private suspend fun ask(path: String, parameters: Map<String, Any> = emptyMap()): JsonElement? {
        val answer = lookups.get(RadioHost.DEEZER, path, parameters)
        val error = answer["error"] ?: return answer
        when (val code = error["code"].number) {
            NOT_FOUND -> return null
            QUOTA_EXCEEDED -> lookups.pause(RadioHost.DEEZER, QUOTA_WINDOW_MS)
            else -> throw RadioLookupException("DEEZER answered error $code")
        }
        throw RadioLookupException("DEEZER answered that its quota is used up")
    }

    private fun JsonElement.facts() = RecordingFacts(
        title = this["title"].text.orEmpty(),
        artist = this["artist"]["name"].text.orEmpty(),
        durationMs = this["duration"].number?.times(1_000),
        isrc = this["isrc"].text,
    )

    private fun songOf(entry: JsonElement): KnownSong? {
        val facts = entry.facts()
        if (facts.title.isEmpty() || facts.artist.isEmpty()) return null
        return KnownSong(facts.title, listOf(facts.artist), facts.durationMs, facts.isrc)
    }

    private companion object {
        const val SEARCH_LIMIT = 10
        const val RADIO_LIMIT = 40
        const val NOT_FOUND = 800L
        const val QUOTA_EXCEEDED = 4L

        /** Deezer counts 50 requests per 5 seconds. */
        const val QUOTA_WINDOW_MS = 5_000L
    }
}
