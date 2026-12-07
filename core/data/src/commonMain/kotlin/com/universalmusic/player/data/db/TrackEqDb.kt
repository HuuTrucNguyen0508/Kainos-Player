package com.universalmusic.player.data.db

import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.EqStore
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.domain.failure.StorageArea
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq

class DbEqStore(storage: KainosStorage) : EqStore {
    private val storage = AreaStorage(storage, StorageArea.LOCAL_SCAN)

    override suspend fun readAll(): List<StoredEq> = storage.read { db ->
        db.trackEqQueries.selectAll().executeAsList().map { row ->
            StoredEq(
                location = row.location,
                contentLength = row.content_length,
                fileModifiedMs = row.file_modified_ms,
                autoOrigin = when (row.auto_origin) {
                    ORIGIN_MEASURED -> EqOrigin.MEASURED
                    ORIGIN_SYNCED -> EqOrigin.SYNCED
                    else -> null
                },
                eq = TrackEq(
                    auto = EqCurve.parse(row.auto_curve),
                    custom = EqCurve.parse(row.custom_curve),
                    customEditedAtMs = row.custom_edited_at_ms,
                ),
            )
        }
    }

    override suspend fun upsert(rows: List<StoredEq>) {
        if (rows.isEmpty()) return
        storage.write { db ->
            for (row in rows) {
                db.trackEqQueries.upsert(
                    row.location,
                    row.contentLength,
                    row.fileModifiedMs,
                    row.eq.auto?.encode(),
                    when (row.autoOrigin) {
                        EqOrigin.MEASURED -> ORIGIN_MEASURED
                        EqOrigin.SYNCED -> ORIGIN_SYNCED
                        null -> null
                    },
                    row.eq.custom?.encode(),
                    row.eq.customEditedAtMs,
                )
            }
        }
    }

    private companion object {
        const val ORIGIN_MEASURED = "measured"
        const val ORIGIN_SYNCED = "synced"
    }
}
