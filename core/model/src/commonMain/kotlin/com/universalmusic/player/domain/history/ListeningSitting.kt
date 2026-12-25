package com.universalmusic.player.domain.history

import com.universalmusic.player.domain.model.Track

data class ListeningSitting(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val tracks: List<Track>,
    val listenedMs: Long,
    val topArtists: List<String>,
)
