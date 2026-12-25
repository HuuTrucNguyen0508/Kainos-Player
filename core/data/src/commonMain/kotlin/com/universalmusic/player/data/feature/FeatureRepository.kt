package com.universalmusic.player.data.feature

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.loudness.loudnessLocationKey
import com.universalmusic.player.data.sync.FeatureSyncDocument
import com.universalmusic.player.data.sync.exportFeatures
import com.universalmusic.player.data.sync.importFeatures
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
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
 * Every stored analysis, held in memory so a station can compare a whole library without a database
 * read. [record] and [import] write through to [store]; a null store keeps them for this run.
 */
class FeatureRepository(private val store: FeatureStore?) : FeatureCatalog {
    private val _rows = MutableStateFlow<Map<String, StoredFeatures>>(emptyMap())
    /** Keyed by plain location; see [loudnessLocationKey]. */
    val rows: StateFlow<Map<String, StoredFeatures>> = _rows.asStateFlow()
    private val writes = Mutex()

    /** Reads the stored rows once; rows recorded before this finishes are kept over stored ones. */
    suspend fun load() {
        val stored = store?.readAll().orEmpty()
        _rows.update { current -> stored.associateBy(StoredFeatures::location) + current }
    }

    override fun stored(location: String): StoredFeatures? = _rows.value[loudnessLocationKey(location)]

    fun observe(location: String): Flow<StoredFeatures?> = rows.map { it[loudnessLocationKey(location)] }.distinctUntilChanged()

    /** What similarity compares; null for a track without a local file and for an outdated analysis, whose numbers mean something else. */
    fun featuresOf(track: Track): TrackFeatures? =
        storedFor(track)?.takeIf { it.version == StoredFeatures.ANALYSIS_VERSION }?.features

    /** The track's own ISRC, else the one in the tags of its local file. */
    fun isrcOf(track: Track): String? = isrcOrNull(track.isrc) ?: storedFor(track)?.isrc

    fun waveformOf(location: String): Waveform? = stored(location)?.features?.waveform

    private fun storedFor(track: Track): StoredFeatures? =
        (track.sourceFor(ProviderId.LOCAL)?.handle as? PlaybackHandle.Url)?.let { stored(it.url) }

    override suspend fun record(rows: List<StoredFeatures>) = writes.withLock { write(rows) }

    private suspend fun write(rows: List<StoredFeatures>) {
        if (rows.isEmpty()) return
        val keyed = rows.map { it.copy(location = loudnessLocationKey(it.location)) }
        store?.upsert(keyed)
        _rows.update { it + keyed.associateBy(StoredFeatures::location) }
    }

    /** How many of [subjects] have an analysis, this device's or a peer's. */
    fun analysedCount(subjects: List<LoudnessSubject>): Int = subjects.count { stored(it.location)?.features != null }

    /** This device's own analyses of [subjects], for a Home sync peer. */
    fun export(deviceId: String, subjects: List<FeatureSubject>): FeatureSyncDocument =
        exportFeatures(deviceId, ::stored, subjects)

    /** Stores the peer's analyses of files this device did not measure itself; returns how many rows changed. */
    suspend fun import(remote: FeatureSyncDocument, subjects: List<FeatureSubject>): Int = writes.withLock {
        val received = importFeatures(remote, subjects, ::stored)
        write(received)
        received.size
    }
}
