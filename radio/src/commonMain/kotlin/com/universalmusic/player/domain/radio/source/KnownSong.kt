package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.radio.RadioCandidate
import kotlinx.serialization.Serializable

/** A suggested song as the lookup cache keeps it. */
@Serializable
internal data class KnownSong(
    val title: String,
    val artists: List<String>,
    val durationMs: Long? = null,
    val isrc: String? = null,
) {
    fun toCandidate() = RadioCandidate(title, artists, durationMs, isrc)
}
