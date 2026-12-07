package com.universalmusic.player.data.sync

import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.data.equalizer.hasLaterEditThan
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.serialization.Serializable

/**
 * Per-track equalizer curves of local files: the PC's analysed curves, which a phone cannot make,
 * and every device's own edits, newest edit winning. Hubs from before EQ sync answer 404 and the
 * client skips the exchange.
 */
const val HOME_LAN_SYNC_PATH_V3_EQ = "/kainos-sync/v3/eq"

interface EqSyncPort {
    fun export(deviceId: String): EqSyncDocument

    /** Stores what the peer sent about this device's files; returns how many rows changed. */
    suspend fun import(remote: EqSyncDocument): Int
}

@Serializable
data class EqSyncDocument(
    val deviceId: String = "",
    val entries: List<EqSyncEntry> = emptyList(),
)

/**
 * One library file, named by its portable `lc1:` content key and its basename. [auto] is the
 * sender's own analysis (never one it received). [customEditedAtMs] stamps the last edit; with it,
 * a null [custom] is a reset to auto. Curves travel as [EqCurve.encode] text.
 */
@Serializable
data class EqSyncEntry(
    val contentKey: String? = null,
    val fileName: String,
    val auto: String? = null,
    val custom: String? = null,
    val customEditedAtMs: Long? = null,
    /** Includes files without a curve in the sender's collision check. */
    val basenameUnique: Boolean = true,
)

/** This device's own analyses and every known edit of the library files in [subjects]. */
fun exportEq(
    deviceId: String,
    rows: (String) -> StoredEq?,
    subjects: List<LoudnessSubject>,
    includeAuto: Boolean = true,
): EqSyncDocument {
    val nameCounts = subjects.mapNotNull { it.fileName }.groupingBy { it }.eachCount()
    return EqSyncDocument(
        deviceId = deviceId,
        entries = subjects.mapNotNull { subject ->
            val row = rows(subject.location) ?: return@mapNotNull null
            val fileName = subject.fileName ?: return@mapNotNull null
            val auto = row.eq.auto?.takeIf { includeAuto && row.measuredFor(subject) }
            val edited = row.eq.customEditedAtMs
            if (auto == null && edited == null) return@mapNotNull null
            EqSyncEntry(
                contentKey = subject.contentKey,
                fileName = fileName,
                auto = auto?.encode(),
                custom = row.eq.custom?.takeIf { edited != null }?.encode(),
                customEditedAtMs = edited,
                basenameUnique = nameCounts[fileName] == 1,
            )
        },
    )
}

/**
 * Rows for this device's files that [remote] changes, matched like loudness except that a unique
 * basename matches even when the content keys differ: a phone often holds another encode or a
 * retag of the PC's file (16-bit FLAC, an edited MP3 tag), and a tonal curve fits those where a
 * loudness measurement might not. An auto curve is
 * taken unless this device analysed the same file itself; an edit is taken when it is newer than
 * this device's last edit of that file.
 */
fun importEq(remote: EqSyncDocument, subjects: List<LoudnessSubject>, rows: (String) -> StoredEq?): List<StoredEq> {
    val match = PortableFileMatch(remote.entries, subjects, EqSyncEntry::contentKey, EqSyncEntry::fileName, EqSyncEntry::basenameUnique,
        sameContentOnly = false)
    return subjects.mapNotNull { subject ->
        val entry = match.entryFor(subject) ?: return@mapNotNull null
        val existing = rows(subject.location)
            ?: StoredEq(subject.location, subject.contentLength, subject.fileModifiedMs, autoOrigin = null, eq = TrackEq())
        var next = existing
        val auto = EqCurve.parse(entry.auto)
        if (auto != null && !existing.measuredFor(subject)) {
            next = next.copy(
                contentLength = subject.contentLength,
                fileModifiedMs = subject.fileModifiedMs,
                autoOrigin = EqOrigin.SYNCED,
                eq = next.eq.copy(auto = auto),
            )
        }
        val custom = EqCurve.parse(entry.custom)
        // A custom text that does not parse is never read as a reset.
        if (entry.custom == null || custom != null) {
            val withEdit = next.eq.copy(custom = custom, customEditedAtMs = entry.customEditedAtMs)
            if (withEdit.hasLaterEditThan(existing.eq)) next = next.copy(eq = withEdit)
        }
        next.takeIf { it != rows(subject.location) && (it.autoOrigin != null || it.eq.customEditedAtMs != null) }
    }
}
