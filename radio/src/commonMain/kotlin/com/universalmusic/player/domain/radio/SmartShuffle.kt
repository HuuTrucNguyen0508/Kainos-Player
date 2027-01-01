package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.SMART_SHUFFLE_WINDOW
import com.universalmusic.player.domain.model.Track

/** A single proposed edit in playback order. The session rejects it if the queue has since changed. */
class SmartShufflePlan(val expected: PlaybackQueue, val upcomingIds: List<String>, val analysed: Int) {
    val considered: Int get() = minOf(SMART_SHUFFLE_WINDOW, upcomingIds.size)
}

fun planSmartShuffle(queue: PlaybackQueue, features: (Track) -> TrackFeatures?): SmartShufflePlan? {
    val current = queue.current ?: return null
    val upcoming = queue.upcoming
    if (upcoming.size < 2) return null
    val window = listOf(current) + upcoming.take(SMART_SHUFFLE_WINDOW + 1)
    val sounds = window.map { features(it.track) }
    val points = window.mapIndexedNotNull { index, item -> sounds[index]?.let { item.track to it } }
    // With fewer than three measured songs, every order has the same pair or none at all.
    if (points.size < 3) return null
    val space = SoundSpace(points)
    val fixed = BooleanArray(window.size) { it == 0 || window[it].isPlayNext || sounds[it] == null }
    for (i in 1..window.lastIndex) {
        if (window[i - 1].track.leadsInto(window[i].track)) {
            fixed[i - 1] = true
            fixed[i] = true
        }
    }

    // The following track anchors the last join without taking part in the reorder.
    if (upcoming.size > SMART_SHUFFLE_WINDOW) fixed[window.lastIndex] = true
    val order = window.indices.toMutableList()
    fun repeats(a: Int, b: Int) = window[a].track.canonicalId == window.getOrNull(b)?.track?.canonicalId
    fun cost(a: Int, b: Int): Double {
        val left = sounds.getOrNull(a) ?: return 0.0
        val right = sounds.getOrNull(b) ?: return 0.0
        return space.distance(left, right)
    }

    // Reversing a run preserves its internal distances. Only the two joins at its ends change.
    // Never cross an album run, a listener's Play next or a song we cannot compare.
    for (first in 1 until order.lastIndex) {
        if (fixed[first]) continue
        val before = order[first - 1]
        for (last in first + 1..order.lastIndex) {
            if (fixed[last]) break
            val after = order.getOrNull(last + 1) ?: -1
            if (repeats(before, order[last]) || repeats(order[first], after)) continue
            val old = cost(before, order[first]) + cost(order[last], after)
            val new = cost(before, order[last]) + cost(order[first], after)
            // Ignore roundoff when the two orders have effectively equal distances.
            if (new + 1e-9 < old) order.subList(first, last + 1).reverse()
        }
    }
    if (order.indices.all { order[it] == it }) return null
    val ids = upcoming.mapIndexed { i, item -> order.getOrNull(i + 1)?.let { window[it].id } ?: item.id }
    return SmartShufflePlan(queue, ids, sounds.drop(1).take(SMART_SHUFFLE_WINDOW).count { it != null })
}

private fun Track.leadsInto(next: Track): Boolean {
    val albumId = album?.canonicalId?.takeIf { it.isNotBlank() } ?: return false
    if (next.album?.canonicalId != albumId) return false
    val number = trackNumber ?: return false
    val disc = discNumber ?: 1
    val nextDisc = next.discNumber ?: 1
    return (nextDisc == disc && next.trackNumber == number + 1) ||
        (nextDisc == disc + 1 && next.trackNumber == 1)
}
