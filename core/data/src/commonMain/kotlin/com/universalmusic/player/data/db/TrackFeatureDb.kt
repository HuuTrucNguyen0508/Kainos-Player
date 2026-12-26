package com.universalmusic.player.data.db

import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.FeatureStore
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.domain.failure.StorageArea
import com.universalmusic.player.domain.playback.EqBands

class DbFeatureStore(storage: KainosStorage) : FeatureStore {
    private val storage = AreaStorage(storage, StorageArea.LOCAL_SCAN)

    /** Leaves out rows it cannot understand, so their files are analysed or synced again. */
    override suspend fun readAll(): List<StoredFeatures> = storage.read { db ->
        db.trackFeatureQueries.selectAll().executeAsList().mapNotNull { row ->
            val origin = when (row.origin) {
                ORIGIN_MEASURED -> FeatureOrigin.MEASURED
                ORIGIN_SYNCED -> FeatureOrigin.SYNCED
                else -> return@mapNotNull null
            }
            val features = if (row.waveform == null) null else row.features() ?: return@mapNotNull null
            StoredFeatures(row.location, row.content_length, row.file_modified_ms, features, row.isrc, origin, row.version.toInt())
        }
    }

    override suspend fun upsert(rows: List<StoredFeatures>) {
        if (rows.isEmpty()) return
        storage.write { db ->
            for (row in rows) {
                val features = row.features
                db.trackFeatureQueries.upsert(
                    row.location,
                    row.contentLength,
                    row.fileModifiedMs,
                    row.version.toLong(),
                    features?.bpm,
                    features?.bpmConfidence,
                    features?.energyDb,
                    features?.dynamicsDb,
                    features?.onsetRate,
                    features?.bands?.joinToString(","),
                    features?.waveform?.encode(),
                    row.isrc,
                    when (row.origin) {
                        FeatureOrigin.MEASURED -> ORIGIN_MEASURED
                        FeatureOrigin.SYNCED -> ORIGIN_SYNCED
                    },
                )
            }
        }
    }

    private fun Track_feature.features(): TrackFeatures? {
        val levels = bands?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == EqBands.COUNT } ?: return null
        return TrackFeatures(
            bpm = bpm,
            bpmConfidence = bpm_confidence ?: return null,
            energyDb = energy_db ?: return null,
            dynamicsDb = dynamics_db ?: return null,
            onsetRate = onset_rate ?: return null,
            bands = levels,
            waveform = Waveform.parse(waveform) ?: return null,
        )
    }

    private companion object {
        const val ORIGIN_MEASURED = "measured"
        const val ORIGIN_SYNCED = "synced"
    }
}
