package com.universalmusic.player.data.equalizer

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.sync.EqSyncDocument
import com.universalmusic.player.data.sync.exportEq
import com.universalmusic.player.data.sync.importEq
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Every stored curve, held in memory so the player can look one up on any thread without a
 * database read. [record] and [edit] write through to [store]; [preview] changes memory only, so a
 * slider drag is heard at once and saved when it settles. A null store keeps curves for this run.
 */
class EqualizerRepository(private val store: EqStore?) : EqCatalog {
    private val _rows = MutableStateFlow<Map<String, StoredEq>>(emptyMap())
    val rows: StateFlow<Map<String, StoredEq>> = _rows.asStateFlow()
    private val writes = Mutex()

    /** Reads the stored rows once; rows recorded before this finishes are kept over stored ones. */
    suspend fun load() {
        val stored = store?.readAll().orEmpty()
        _rows.update { current -> stored.associateBy(StoredEq::location) + current }
    }

    override fun equalizerOf(location: String): EqCurve? = stored(location)?.eq?.applied

    override fun stored(location: String): StoredEq? = _rows.value[eqLocationKey(location)]

    fun observe(location: String): Flow<TrackEq?> = rows.map { it[eqLocationKey(location)]?.eq }.distinctUntilChanged()

    override suspend fun record(rows: List<StoredEq>) {
        if (rows.isEmpty()) return
        writes.withLock {
            val current = _rows.value
            // A row built from an older snapshot (an analysis, a sync) never undoes a newer edit.
            val keyed = rows.map { row ->
                val key = eqLocationKey(row.location)
                val now = current[key]?.eq
                val keep = now != null && (now.customEditedAtMs ?: Long.MIN_VALUE) > (row.eq.customEditedAtMs ?: Long.MIN_VALUE)
                row.copy(location = key, eq = if (keep) row.eq.copy(custom = now!!.custom, customEditedAtMs = now.customEditedAtMs) else row.eq)
            }
            store?.upsert(keyed)
            _rows.update { it + keyed.associateBy(StoredEq::location) }
        }
    }

    /** Hears [custom] on [location] now without saving or stamping it. */
    fun preview(location: String, custom: EqCurve) {
        val key = eqLocationKey(location)
        _rows.update { current -> current + (key to withCustom(current[key], key, custom, current[key]?.eq?.customEditedAtMs)) }
    }

    /** Saves the user's curve for [location]; null resets it to auto. Stamped so the newest edit wins over Home sync. */
    suspend fun edit(location: String, custom: EqCurve?, editedAtMs: Long) {
        val key = eqLocationKey(location)
        writes.withLock {
            // Saves launched close together may run out of order; the later edit wins.
            if ((_rows.value[key]?.eq?.customEditedAtMs ?: Long.MIN_VALUE) > editedAtMs) return
            val row = withCustom(_rows.value[key], key, custom, editedAtMs)
            store?.upsert(listOf(row))
            _rows.update { current -> current + (key to row) }
        }
    }

    private fun withCustom(row: StoredEq?, key: String, custom: EqCurve?, editedAtMs: Long?): StoredEq =
        (row ?: StoredEq(key, null, null, autoOrigin = null, eq = TrackEq())).let { it.copy(eq = it.eq.copy(custom = custom, customEditedAtMs = editedAtMs)) }

    /** How many of [subjects] analysis has reached, curve or not. */
    fun analysedCount(subjects: List<LoudnessSubject>): Int = subjects.count { stored(it.location)?.autoOrigin != null }

    /** This device's analyses and every edit of [subjects], for a Home sync peer. */
    fun export(deviceId: String, subjects: List<LoudnessSubject>): EqSyncDocument = exportEq(deviceId, ::stored, subjects)

    /** Stores what [remote] sent about this device's [subjects]; returns how many rows changed. */
    suspend fun import(remote: EqSyncDocument, subjects: List<LoudnessSubject>): Int {
        val received = importEq(remote, subjects, ::stored)
        record(received)
        return received.size
    }
}
