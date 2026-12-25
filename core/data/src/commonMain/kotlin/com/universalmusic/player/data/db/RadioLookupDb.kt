package com.universalmusic.player.data.db

import com.universalmusic.player.domain.failure.StorageArea
import com.universalmusic.player.domain.radio.RadioLookupCache
import com.universalmusic.player.domain.radio.RadioLookupCache.CachedLookup
import com.universalmusic.player.platform.currentTimeMillis
import kotlin.concurrent.Volatile

class DbRadioLookupCache(
    storage: KainosStorage,
    private val clock: () -> Long = { currentTimeMillis() },
) : RadioLookupCache {
    private val storage = AreaStorage(storage, StorageArea.LOCAL_SCAN)

    @Volatile
    private var pruned = false

    /** An answer from the future (the clock was set back) counts as old, or it would never expire. */
    override suspend fun find(key: String, maxAgeMs: Long): CachedLookup? = storage.read { db ->
        db.radioLookupQueries.find(key).executeAsOneOrNull()
            ?.takeIf { clock() - it.fetched_at_ms in 0..maxAgeMs }
            ?.let { CachedLookup(it.answer_json) }
    }

    /** The first store of a run also drops what nobody would accept any more. */
    override suspend fun store(key: String, answerJson: String?) {
        storage.write { db ->
            if (!pruned) db.radioLookupQueries.deleteBefore(clock() - KEEP_MS)
            db.radioLookupQueries.store(key, answerJson, clock())
        }
        pruned = true
    }

    private companion object {
        /** The longest any lookup is kept: a song's identity. */
        const val KEEP_MS = 30 * 24 * 60 * 60 * 1_000L
    }
}
