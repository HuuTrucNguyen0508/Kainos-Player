package com.universalmusic.player.domain.radio

private const val LIGHTEST = 0.25
private const val HEAVIEST = 1.6
private const val BACK_TO_NEUTRAL = 0.05
private const val NEUTRAL_ENOUGH = 0.001

/** What a reaction does to the routes that suggested the song. */
internal enum class Reaction(val factor: Double) {
    /** Next within 30 s. Gentle, because one normal evening skips a fifth of everything. */
    QUICK_SKIP(0.72),
    FINISHED(1.06),
    HEARTED(1.25),
}

/** Moves only [paths], the routes really behind the song; its artist and the other seeds are not judged. */
internal fun Map<String, Double>.reactedTo(paths: List<RadioPath>, reaction: Reaction): Map<String, Double> =
    this + paths.associate { it.key to ((this[it.key] ?: 1.0) * reaction.factor).coerceIn(LIGHTEST, HEAVIEST) }

/** After each station song every weight forgets a little, so an old mood does not rule the station. */
internal fun Map<String, Double>.relaxed(): Map<String, Double> =
    mapValues { it.value + (1.0 - it.value) * BACK_TO_NEUTRAL }.filterValues { it < 1 - NEUTRAL_ENOUGH || it > 1 + NEUTRAL_ENOUGH }
