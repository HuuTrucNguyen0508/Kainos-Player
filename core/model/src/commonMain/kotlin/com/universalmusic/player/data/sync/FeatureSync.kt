package com.universalmusic.player.data.sync

import kotlinx.serialization.Serializable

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

/** One library file, matched like [EqSyncEntry]: by `lc1:` content key, then unique basename. */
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
)
