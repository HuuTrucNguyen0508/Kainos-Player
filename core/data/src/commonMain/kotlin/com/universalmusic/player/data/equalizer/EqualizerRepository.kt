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
import kotlinx.coroutines.flow.updateAndGet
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
    private val editSequence = MutableStateFlow(0L)
    private val savedSequences = mutableMapOf<String, Long>()
    private class Preview(val curve: EqCurve)
    private val previews = MutableStateFlow<Map<String, Preview>>(emptyMap())

    /** Reads the stored rows once; rows recorded before this finishes are kept over stored ones. */
    suspend fun load() {
        val stored = store?.readAll().orEmpty()
        _rows.update { current -> stored.associateBy(StoredEq::location) + current }
    }

    override fun equalizerOf(location: String): EqCurve? {
        val key = eqLocationKey(location)
        return previews.value[key]?.curve ?: _rows.value[key]?.eq?.applied
    }

    override fun stored(location: String): StoredEq? = _rows.value[eqLocationKey(location)]

    fun observe(location: String): Flow<TrackEq?> = rows.map { it[eqLocationKey(location)]?.eq }.distinctUntilChanged()

    override suspend fun record(rows: List<StoredEq>) {
        if (rows.isEmpty()) return
        writes.withLock {
            val current = _rows.value
            val keyed = rows.map { row ->
                val key = eqLocationKey(row.location)
                val now = current[key]?.eq
                val eq = if (now != null && now.hasLaterEditThan(row.eq)) {
                    row.eq.copy(custom = now.custom, customEditedAtMs = now.customEditedAtMs)
                } else row.eq
                row.copy(location = key, eq = eq)
            }
            writeRows(keyed)
        }
    }

    /** Hears [custom] on [location] now without saving or stamping it. */
    fun preview(location: String, custom: EqCurve) {
        val key = eqLocationKey(location)
        val preview = Preview(custom)
        previews.update { it + (key to preview) }
    }

    /** Reserve before launching a save, so waiting coroutines cannot reorder local edits. */
    fun nextEditSequence(): Long = editSequence.updateAndGet { it + 1 }

    /** Saves the user's curve for [location]; null resets it to auto. */
    suspend fun edit(location: String, custom: EqCurve?, editedAtMs: Long, sequence: Long = nextEditSequence()) {
        val key = eqLocationKey(location)
        val preview = previews.value[key]?.takeIf { custom == null || it.curve == custom }
        try {
            writes.withLock {
                if (sequence <= (savedSequences[key] ?: 0L)) return
                val row = _rows.value[key]
                val storedStamp = row?.eq?.customEditedAtMs
                val stamp = if (storedStamp == null) editedAtMs
                    else maxOf(editedAtMs, storedStamp.coerceAtMost(Long.MAX_VALUE - 1) + 1)
                writeRows(listOf(withCustom(row, key, custom, stamp)))
                savedSequences[key] = sequence
            }
        } finally {
            // A save can finish after the next drag has already started.
            if (preview != null) previews.update { if (it[key] === preview) it - key else it }
        }
    }

    private suspend fun writeRows(rows: List<StoredEq>) {
        if (rows.isEmpty()) return
        store?.upsert(rows)
        _rows.update { it + rows.associateBy(StoredEq::location) }
    }

    private fun withCustom(row: StoredEq?, key: String, custom: EqCurve?, editedAtMs: Long?): StoredEq =
        (row ?: StoredEq(key, null, null, autoOrigin = null, eq = TrackEq())).let { it.copy(eq = it.eq.copy(custom = custom, customEditedAtMs = editedAtMs)) }

    /** How many of [subjects] analysis has reached, curve or not. */
    fun analysedCount(subjects: List<LoudnessSubject>): Int = subjects.count { stored(it.location)?.autoOrigin != null }

    /** This device's analyses and every edit of [subjects], for a Home sync peer. */
    fun export(deviceId: String, subjects: List<LoudnessSubject>, includeAuto: Boolean = true): EqSyncDocument =
        exportEq(deviceId, ::stored, subjects, includeAuto)

    /** Counts the edits and analyses from [remote] newer than this device's, and writes them when [apply] is true. */
    suspend fun import(remote: EqSyncDocument, subjects: List<LoudnessSubject>, apply: Boolean = true): Int = writes.withLock {
        val received = importEq(remote, subjects, ::stored)
        if (apply) writeRows(received.map { it.copy(location = eqLocationKey(it.location)) })
        received.size
    }
}
