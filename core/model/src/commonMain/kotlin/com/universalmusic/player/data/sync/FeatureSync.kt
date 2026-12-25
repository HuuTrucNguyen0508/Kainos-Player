package com.universalmusic.player.data.sync

import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.FeatureSubject
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.feature.isrcOrNull
import com.universalmusic.player.domain.matching.TrackNormalizer
import com.universalmusic.player.domain.playback.EqBands
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Track analyses of local files, which only a device with ffmpeg makes: tempo, energy, spectrum,
 * waveform and ISRC. Hubs from before feature sync answer 404 and the client skips the exchange.
 */
const val HOME_LAN_SYNC_PATH_V3_FEATURES = "/kainos-sync/v3/features"

interface FeatureSyncPort {
    fun export(deviceId: String): FeatureSyncDocument

    /** Stores what the peer sent about this device's files; returns how many rows changed. */
    suspend fun import(remote: FeatureSyncDocument): Int
}

@Serializable
data class FeatureSyncDocument(
    val deviceId: String = "",
    val entries: List<FeatureSyncEntry> = emptyList(),
)

/**
 * One library file, matched by its `lc1:` content key, or by a unique basename when [title] and
 * [durationMs] agree too.
 */
@Serializable
data class FeatureSyncEntry(
    val contentKey: String? = null,
    val fileName: String,
    val version: Int,
    val bpm: Double? = null,
    val bpmConfidence: Double = 0.0,
    val energyDb: Double,
    val dynamicsDb: Double,
    val onsetRate: Double,
    val bands: List<Double>,
    /** [com.universalmusic.player.data.feature.Waveform.encode] text. */
    val waveform: String,
    val isrc: String? = null,
    val basenameUnique: Boolean = true,
    val title: String? = null,
    val durationMs: Long? = null,
)

/** Two copies of one recording may differ this much; two versions of a song seldom differ less. */
private const val SAME_LENGTH_MS = 1_000L

/** What this device measured itself of [subjects]; values it received are not passed on. */
fun exportFeatures(deviceId: String, rows: (String) -> StoredFeatures?, subjects: List<FeatureSubject>): FeatureSyncDocument {
    val nameCounts = subjects.mapNotNull { it.file.fileName }.groupingBy { it }.eachCount()
    return FeatureSyncDocument(
        deviceId = deviceId,
        entries = subjects.mapNotNull { subject ->
            val row = rows(subject.file.location)?.takeIf { it.measuredFor(subject.file) }
            val features = row?.features?.takeIf { it.isValid() } ?: return@mapNotNull null
            val fileName = subject.file.fileName ?: return@mapNotNull null
            FeatureSyncEntry(
                contentKey = subject.file.contentKey,
                fileName = fileName,
                version = row.version,
                bpm = features.bpm?.rounded(10),
                bpmConfidence = features.bpmConfidence.rounded(100),
                energyDb = features.energyDb.rounded(10),
                dynamicsDb = features.dynamicsDb.rounded(10),
                onsetRate = features.onsetRate.rounded(100),
                bands = features.bands.map { it.rounded(10) },
                waveform = features.waveform.encode(),
                isrc = row.isrc,
                basenameUnique = nameCounts[fileName] == 1,
                title = subject.title,
                durationMs = subject.file.durationMs,
            )
        },
    )
}

/**
 * Rows for this device's files that [remote] changes. A file this device measured itself keeps its
 * own values. A match by basename alone also needs the same title and length, unlike an EQ curve: an
 * ISRC or a waveform of another version would be wrong, where a curve would only be a little off.
 * For the same reason a file that changed and has no match any more loses the values it had.
 */
fun importFeatures(
    remote: FeatureSyncDocument,
    subjects: List<FeatureSubject>,
    rows: (String) -> StoredFeatures?,
): List<StoredFeatures> {
    val match = PortableFileMatch(remote.entries, subjects.map { it.file }, FeatureSyncEntry::contentKey, FeatureSyncEntry::fileName,
        FeatureSyncEntry::basenameUnique, sameContentOnly = false)
    return subjects.mapNotNull { subject ->
        val file = subject.file
        val existing = rows(file.location)
        if (existing?.measuredFor(file) == true) return@mapNotNull null
        val entry = match.entryFor(file)?.takeIf { it.describes(subject) }
        val features = entry?.features()
        when {
            features != null -> StoredFeatures(file.location, file.contentLength, file.fileModifiedMs, features, isrcOrNull(entry.isrc),
                FeatureOrigin.SYNCED, entry.version).takeIf { it != existing }
            existing?.origin == FeatureOrigin.SYNCED && existing.features != null &&
                (existing.contentLength != file.contentLength || existing.fileModifiedMs != file.fileModifiedMs) ->
                StoredFeatures(file.location, file.contentLength, file.fileModifiedMs, null, null, FeatureOrigin.SYNCED)
            else -> null
        }
    }
}

private fun FeatureSyncEntry.describes(subject: FeatureSubject): Boolean {
    if (contentKey != null && contentKey == subject.file.contentKey) return true
    val length = subject.file.durationMs ?: return false
    if (durationMs == null || abs(durationMs - length) > SAME_LENGTH_MS) return false
    val name = title?.let(TrackNormalizer::fold)?.ifBlank { null } ?: return false
    return name == subject.title?.let(TrackNormalizer::fold)
}

/** Null for an entry this build cannot use: another analysis version, or values that make no sense. */
private fun FeatureSyncEntry.features(): TrackFeatures? {
    if (version != StoredFeatures.ANALYSIS_VERSION) return null
    val waveform = Waveform.parse(waveform) ?: return null
    return TrackFeatures(bpm, bpmConfidence, energyDb, dynamicsDb, onsetRate, bands, waveform).takeIf { it.isValid() }
}

private fun TrackFeatures.isValid(): Boolean =
    (bpm == null || bpm.isFinite() && bpm > 0) && bpmConfidence in 0.0..1.0 && energyDb.isFinite() &&
        dynamicsDb.isFinite() && onsetRate.isFinite() && bands.size == EqBands.COUNT && bands.all { it.isFinite() }

private fun Double.rounded(steps: Int): Double = (this * steps).roundToLong() / steps.toDouble()
