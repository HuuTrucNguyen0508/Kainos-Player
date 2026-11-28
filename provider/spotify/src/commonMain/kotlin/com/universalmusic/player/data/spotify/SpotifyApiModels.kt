package com.universalmusic.player.data.spotify

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class SpotifyPaging<T>(
    val items: List<T> = emptyList(),
    val total: Int = 0,
    val limit: Int = 0,
    val offset: Int = 0,
    val next: String? = null,
)

@Serializable
internal data class SpotifySearchResponse(
    val tracks: SpotifyPaging<SpotifyTrack>? = null,
    val albums: SpotifyPaging<SpotifyAlbum>? = null,
    val artists: SpotifyPaging<SpotifyArtist>? = null,
    val playlists: SpotifyPaging<SpotifyPlaylist?>? = null,
)

@Serializable
internal data class SpotifyTrack(
    val id: String,
    val name: String,
    val duration_ms: Long? = null,
    val explicit: Boolean = false,
    val artists: List<SpotifyArtist> = emptyList(),
    val album: SpotifyAlbum? = null,
    val external_ids: SpotifyExternalIds? = null,
    val uri: String? = null,
    val is_playable: Boolean? = null,
    val track_number: Int? = null,
    val disc_number: Int? = null,
)

@Serializable
internal data class SpotifyExternalIds(
    val isrc: String? = null,
)

@Serializable
internal data class SpotifyAlbum(
    val id: String,
    val name: String,
    val artists: List<SpotifyArtist> = emptyList(),
    val images: List<SpotifyImage> = emptyList(),
    val release_date: String? = null,
    val tracks: SpotifyPaging<SpotifyTrack>? = null,
    val total_tracks: Int? = null,
    val album_type: String? = null,
)

@Serializable
internal data class SpotifyTopTracksResponse(
    val tracks: List<SpotifyTrack> = emptyList(),
)

@Serializable
internal data class SpotifyArtist(
    val id: String,
    val name: String,
    val images: List<SpotifyImage> = emptyList(),
)

@Serializable
internal data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val description: String? = null,
    val images: List<SpotifyImage>? = null,
    val owner: SpotifyOwner? = null,
    val tracks: SpotifyPlaylistTracks? = null,
    val items: SpotifyPlaylistTracks? = null,
    val snapshot_id: String? = null,
)

@Serializable
internal data class SpotifyPlaylistTracks(
    val total: Int? = null,
    val items: List<SpotifyPlaylistTrack>? = null,
)

@Serializable
internal data class SpotifyPlaylistTrack(
    /** Legacy `/playlists/{id}/tracks` payload field. */
    @Serializable(with = CatalogueTrackOrNull::class) val track: SpotifyTrack? = null,
    /** Current `/playlists/{id}/items` payload field for this Client ID. */
    @Serializable(with = CatalogueTrackOrNull::class) val item: SpotifyTrack? = null,
) {
    fun resolvedTrack(): SpotifyTrack? = item ?: track
}

/**
 * A playlist entry that is not a catalogue track reads as null so the page reader skips it: a local
 * file added to a Spotify playlist (`is_local`, with a null track and album id) or a podcast episode.
 * Any other entry decodes strictly, so a payload change still fails loudly.
 */
internal object CatalogueTrackOrNull : KSerializer<SpotifyTrack?> {
    private val track = SpotifyTrack.serializer()
    override val descriptor = track.nullable.descriptor

    override fun deserialize(decoder: Decoder): SpotifyTrack? {
        val json = decoder as? JsonDecoder ?: return track.nullable.deserialize(decoder)
        val element = json.decodeJsonElement()
        if (element is JsonNull) return null
        val entry = element as? JsonObject
        val notCatalogue = entry != null && (
            entry["is_local"]?.jsonPrimitive?.booleanOrNull == true ||
                (entry["id"] ?: JsonNull) is JsonNull ||
                entry["type"]?.jsonPrimitive?.contentOrNull.let { it != null && it != "track" }
            )
        return if (notCatalogue) null else json.json.decodeFromJsonElement(track, element)
    }

    override fun serialize(encoder: Encoder, value: SpotifyTrack?) = track.nullable.serialize(encoder, value)
}

@Serializable
internal data class SpotifyOwner(
    val id: String? = null,
    val display_name: String? = null,
)

@Serializable
internal data class SpotifyImage(
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
internal data class SpotifySavedTrack(
    val track: SpotifyTrack? = null,
    val added_at: String? = null,
)

@Serializable
internal data class SpotifyUser(
    val id: String,
    val display_name: String? = null,
    val product: String? = null,
)

@Serializable
internal data class SpotifyTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long,
    val scope: String? = null,
)

@Serializable
internal data class SpotifyPlayRequest(
    val uris: List<String>,
    @SerialName("position_ms") val positionMs: Long = 0,
)

@Serializable
internal data class SpotifyDevicesResponse(
    val devices: List<SpotifyDevice> = emptyList(),
)

@Serializable
internal data class SpotifyDevice(
    val id: String? = null,
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("is_restricted") val isRestricted: Boolean = false,
    val name: String? = null,
    val type: String? = null,
    @SerialName("volume_percent") val volumePercent: Int? = null,
)

@Serializable
internal data class SpotifyCurrentPlaybackResponse(
    val device: SpotifyDevice? = null,
    val item: SpotifyPlaybackItem? = null,
    @SerialName("is_playing") val isPlaying: Boolean = false,
    @SerialName("progress_ms") val progressMs: Long? = null,
)

@Serializable
internal data class SpotifyPlaybackItem(
    val id: String? = null,
)

data class SpotifyConnectDevice(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val isRestricted: Boolean,
    val volumePercent: Int?,
)

@Serializable
internal data class SpotifyTransferRequest(
    @SerialName("device_ids") val deviceIds: List<String>,
    val play: Boolean = false,
)
