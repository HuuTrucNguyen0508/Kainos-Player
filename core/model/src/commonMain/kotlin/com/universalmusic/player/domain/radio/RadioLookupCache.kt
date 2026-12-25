package com.universalmusic.player.domain.radio

/** Answers of public lookups kept across restarts, misses included. */
interface RadioLookupCache {
    /** Null when never asked or older than [maxAgeMs]. */
    suspend fun find(key: String, maxAgeMs: Long): CachedLookup?
    suspend fun store(key: String, answerJson: String?)

    data class CachedLookup(val answerJson: String?)

    object None : RadioLookupCache {
        override suspend fun find(key: String, maxAgeMs: Long): CachedLookup? = null
        override suspend fun store(key: String, answerJson: String?) = Unit
    }
}
