package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.model.AlbumRef
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioSource
import com.universalmusic.player.domain.radio.RadioTrackFinder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** YouTube Music's radio for a song. Its suggestions are playable as they come. */
class YouTubeMusicSource(lookups: RadioLookups) : RadioSource {
    private val catalog = YouTubeMusicCatalog(lookups)

    override val lane = RadioLane.YOUTUBE

    override suspend fun similarTo(seed: Track): List<RadioCandidate> {
        val videoId = seed.sourceFor(ProviderId.YOUTUBE_MUSIC)?.providerTrackId
            ?: catalog.identify(AskedSong.of(seed))?.videoId
            ?: return emptyList()
        return catalog.radio(videoId).map { song ->
            RadioCandidate(song.title, song.artists, song.durationMs, track = song.toTrack())
        }
    }
}

/** Finds a song in YouTube Music's own catalogue, without the Data API and its daily quota. */
class YouTubeTrackFinder(lookups: RadioLookups) : RadioTrackFinder {
    private val catalog = YouTubeMusicCatalog(lookups)

    override suspend fun find(candidate: RadioCandidate): Track? =
        candidate.track?.takeIf { it.sourceFor(ProviderId.YOUTUBE_MUSIC)?.isPlayable == true }
            ?: catalog.find(AskedSong.of(candidate))?.toTrack()
}

/** The keyless endpoints music.youtube.com itself uses. */
internal class YouTubeMusicCatalog(private val lookups: RadioLookups) {
    /** The catalogue's copy of [song]; null when it has none, or [song] names no artist. */
    suspend fun find(song: AskedSong): YouTubeSong? {
        if (song.readings.isEmpty()) return null
        return lookups.remembered("ytm-song:${song.cacheKey}", YouTubeSong.serializer()) {
            song.readings.firstNotNullOfOrNull { reading ->
                search(reading.searchText).firstOrNull { song.isSameAs(it.facts()) }
            }
        }
    }

    /** The song a station starts from, which may be listed under another credit; see [AskedSong.identify]. */
    suspend fun identify(song: AskedSong): YouTubeSong? {
        if (song.searches.isEmpty()) return null
        // The strict answer comes first because the finder asks for it too, so the two share a search.
        return find(song) ?: lookups.remembered("ytm-seed:${song.cacheKey}", YouTubeSong.serializer()) {
            song.searches.firstNotNullOfOrNull { words -> song.identify(search(words).toList(), { it.artists }) { it.facts() } }
        }
    }

    /** What YouTube Music plays after [videoId], without it. */
    suspend fun radio(videoId: String): List<YouTubeSong> =
        lookups.rememberedNeighbours("ytm-radio:$videoId", YouTubeSong.serializer()) {
            ask("next") {
                put("videoId", videoId)
                put("playlistId", "RDAMVM$videoId")
                put("isAudioOnly", true)
            }
                // A song that also has a video comes with it as its "counterpart".
                .everywhere("playlistPanelVideoRenderer", skip = "counterpart")
                .mapNotNull(::queuedSong)
                .filter { it.videoId != videoId }
                .distinctBy { it.videoId }
                .toList()
        }

    private suspend fun search(query: String): Sequence<YouTubeSong> = ask("search") {
        put("query", query)
        put("params", SONGS_ONLY)
    }.everywhere("musicResponsiveListItemRenderer").mapNotNull(::foundSong)

    private suspend fun ask(endpoint: String, question: JsonObjectBuilder.() -> Unit): JsonElement {
        val body = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", CLIENT_VERSION)
                    put("hl", "en")
                }
            }
            question()
        }
        val answer = lookups.post(RadioHost.YOUTUBE_MUSIC, "/youtubei/v1/$endpoint?prettyPrint=false", body)
        // Every real answer has contents, even one without results.
        return answer["contents"] as? JsonObject ?: throw RadioLookupException("YOUTUBE_MUSIC answered in an unknown form")
    }

    /** Two columns: the title, then "Artist & Artist • Album • 5:03". */
    private fun foundSong(entry: JsonElement): YouTubeSong? {
        val columns = entry["flexColumns"].items.map { it["musicResponsiveListItemFlexColumnRenderer"]["text"].runs }
        val credits = columns.getOrNull(1).orEmpty()
        return song(
            videoId = entry["playlistItemData"]["videoId"].text,
            title = columns.firstOrNull().orEmpty().joinToString(""),
            credits = credits,
            // Last, because an album can be called "4:44".
            length = credits.lastOrNull { lengthPattern.matches(it.trim()) },
        )
    }

    private fun queuedSong(entry: JsonElement): YouTubeSong? = song(
        videoId = entry["videoId"].text,
        title = entry["title"].runs.joinToString(""),
        credits = entry["longBylineText"].runs,
        length = entry["lengthText"].runs.joinToString(""),
    )

    private fun song(videoId: String?, title: String, credits: List<String>, length: String?): YouTubeSong? {
        val artists = credits.map { it.trim() }.takeWhile { it != "•" }.filter { it.isNotEmpty() && it !in nameSeparators }
        if (videoId == null || title.isBlank() || artists.isEmpty()) return null
        return YouTubeSong(videoId, title.trim(), artists, length?.let(::lengthMs))
    }

    private fun lengthMs(text: String): Long? = text.trim().takeIf(lengthPattern::matches)
        ?.split(':')?.fold(0L) { total, part -> total * 60 + part.toLong() }
        ?.takeIf { it > 0 }?.times(1_000)

    /** Untrimmed: the spaces between two runs belong to the title. */
    private val JsonElement?.runs: List<String>
        get() = this["runs"].items.mapNotNull { (it["text"] as? JsonPrimitive)?.content }

    private companion object {
        const val CLIENT_VERSION = "1.20261201.01.00"

        /** The "Songs" filter: catalogue recordings with album and length, no videos or uploads. */
        const val SONGS_ONLY = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
        val lengthPattern = Regex("""\d+(:\d\d){1,2}""")
        val nameSeparators = setOf(",", "&", "x", "and")
    }
}

/** A song of YouTube Music as the lookup cache keeps it. */
@Serializable
internal data class YouTubeSong(
    val videoId: String,
    val title: String,
    /** Lead artist first. */
    val artists: List<String>,
    val durationMs: Long? = null,
) {
    fun facts() = RecordingFacts(title, artists.first(), durationMs, fromYouTube = true)

    /** Shaped as the YouTube provider shapes its Mix entries, so both are one song to the app. */
    fun toTrack(): Track {
        val artwork = Artwork("https://i.ytimg.com/vi/$videoId/hqdefault.jpg", 480, 360)
        return Track(
            canonicalId = "yt:$videoId",
            title = title,
            artists = artists.map { ArtistRef("yt-artist-$it", it) },
            album = AlbumRef("yt-album-$videoId", "YouTube Music", artwork),
            durationMs = durationMs,
            artwork = artwork,
            sources = listOf(
                PlaybackSource(
                    provider = ProviderId.YOUTUBE_MUSIC,
                    providerTrackId = videoId,
                    quality = null,
                    isPlayable = true,
                    handle = PlaybackHandle.ProviderPlayback(ProviderId.YOUTUBE_MUSIC, videoId),
                ),
            ),
        )
    }
}
