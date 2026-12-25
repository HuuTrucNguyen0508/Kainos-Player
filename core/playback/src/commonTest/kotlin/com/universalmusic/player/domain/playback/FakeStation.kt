package com.universalmusic.player.domain.playback

import com.universalmusic.player.data.library.toPersisted
import com.universalmusic.player.domain.continuation.QueueContinuation
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.radio.RadioSpec
import kotlinx.coroutines.CompletableDeferred

internal fun song(title: String): Track =
    track(title, "Artist of $title", provider = ProviderId.YOUTUBE_MUSIC, canonicalId = "yt:$title")

internal fun stationSpec(id: String = "station") = RadioSpec(id, "Seed radio", listOf(song("seed").toPersisted(0)))

/** A station whose answers the test hands out one at a time; `played` in its spec names what it gave. */
internal class FakeStation(
    spec: RadioSpec = stationSpec(),
    override val lowWater: Int = 2,
) : QueueContinuation {
    override var station: RadioSpec = spec
    val requests = mutableListOf<PlaybackQueue>()
    val returned = mutableListOf<String>()
    var running = 0
        private set
    var mostAtOnce = 0
        private set
    private val answers = ArrayDeque<CompletableDeferred<List<Track>>>()

    /** Queues the next answer; without titles the test completes it later. */
    fun answer(vararg titles: String): CompletableDeferred<List<Track>> {
        val answer = CompletableDeferred<List<Track>>()
        if (titles.isNotEmpty()) answer.complete(titles.map(::song))
        answers += answer
        return answer
    }

    fun finish() = answer().also { it.complete(emptyList()) }

    fun fail(times: Int = 1) = repeat(times) { answer().completeExceptionally(IllegalStateException("offline")) }

    override suspend fun nextBatch(queue: PlaybackQueue): List<Track> {
        requests += queue
        running++
        mostAtOnce = maxOf(mostAtOnce, running)
        try {
            val batch = answers.removeFirst().await()
            station = station.copy(played = station.played + batch.map { it.title })
            return batch
        } finally {
            running--
        }
    }

    override fun takenBack(tracks: List<Track>) {
        check(running == 0) { "a request was still running" }
        returned += tracks.map { it.title }
        station = station.copy(played = station.played - tracks.map { it.title }.toSet())
    }
}
