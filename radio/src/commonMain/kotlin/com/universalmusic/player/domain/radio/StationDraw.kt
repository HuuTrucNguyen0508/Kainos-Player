package com.universalmusic.player.domain.radio

import kotlin.math.pow
import kotlin.random.Random

/** A fused song with what decides whether it may be drawn now. */
internal class PoolSong(val song: StationSong, val known: Boolean, val resting: Boolean)

/**
 * Draws the next songs of a batch without putting any back. Better suggestions are likelier, never
 * certain, so two stations from one seed differ.
 */
internal class StationDraw(
    pool: List<PoolSong>,
    private val dials: RadioDials,
    private val random: Random,
    /** Chance factor per lead artist, below 1 after a quick skip. */
    private val chance: (artist: String) -> Double,
    /** Lead artists of the last queued songs, oldest first. */
    tail: List<String?>,
    /** Whether the station's latest songs were known ones, oldest first. */
    recentlyKnown: List<Boolean>,
) {
    private val gamma = DistanceTuning.of(dials.distance).gamma
    private val best = pool.maxOfOrNull { it.song.score } ?: 1.0
    private val pool = pool.toMutableList()
    private val lately = tail.toMutableList()
    private val mix = recentlyKnown.toMutableList()
    private var accepted = 0

    /** Takes the next song out of the pool; null when nothing that is left may play. */
    fun next(): PoolSong? {
        val drawn = drawFrom { !it.resting && spaced(it) }
            // An unvaried song beats a station that ends, but only when it would end.
            ?: if (accepted == 0) drawFrom { !it.resting } ?: drawFrom { true } else null
        return drawn?.also(pool::remove)
    }

    /** Counts a drawn song that found a copy: it shapes the spacing and the mix of what follows. */
    fun accept(drawn: PoolSong) {
        accepted++
        lately += drawn.song.identity.lead
        mix += drawn.known
        pool.removeAll { it.song.identity.families.any(drawn.song.identity.families::contains) }
    }

    private fun drawFrom(allowed: (PoolSong) -> Boolean): PoolSong? = when (dials.familiarity) {
        RadioFamiliarity.MINE -> weighted(pool.filter { it.known && allowed(it) })
        RadioFamiliarity.NEW -> weighted(pool.filter { !it.known && allowed(it) })
        RadioFamiliarity.MIXED -> {
            val (known, unknown) = pool.filter(allowed).partition { it.known }
            val latest = mix.takeLast(MIX_WINDOW - 1)
            val wantsKnown = latest.count { it } + 1 <= KNOWN_SHARE * (latest.size + 1)
            // Lends its place when its side has run out.
            weighted(if (wantsKnown) known else unknown) ?: weighted(if (wantsKnown) unknown else known)
        }
    }

    private fun spaced(candidate: PoolSong): Boolean {
        val lead = candidate.song.identity.lead ?: return true
        return lead !in lately.takeLast(SPACING - 1)
    }

    private fun weighted(songs: List<PoolSong>): PoolSong? {
        if (songs.isEmpty()) return null
        val weights = songs.map { (it.song.score / best).pow(gamma) * (it.song.identity.lead?.let(chance) ?: 1.0) }
        var left = random.nextDouble() * weights.sum()
        songs.forEachIndexed { index, song ->
            left -= weights[index]
            if (left <= 0) return song
        }
        return songs.last()
    }

    companion object {
        /** One song per lead artist within any this many in a row. */
        const val SPACING = 4
        const val KNOWN_SHARE = 0.4

        /** The share is kept over this many songs in a row, this one included. */
        private const val MIX_WINDOW = 10
    }
}
