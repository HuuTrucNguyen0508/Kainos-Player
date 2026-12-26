package com.universalmusic.player.data.local

import com.universalmusic.player.data.feature.FeatureCatalog
import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.FeatureSubject
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What one file gave. Null [features] means it cannot be read, or is too long to be a song. */
data class LocalFeatureAnalysis(val features: TrackFeatures?, val isrc: String?)

/**
 * Decodes one whole file. Null, or an exception, when it could not try (the file is away, the
 * decoder was killed), so the file is asked about again instead of being taken for unreadable.
 */
fun interface LocalFeatureAnalyzer {
    suspend fun analyse(subject: LoudnessSubject): LocalFeatureAnalysis?
}

/** ffmpeg on the desktop and the server hub; null on Android, which receives the results over Home sync. */
expect fun createLocalFeatureAnalyzer(): LocalFeatureAnalyzer?

fun LocalTrack.featureSubject(): FeatureSubject = FeatureSubject(loudnessSubject(), title)

/**
 * Background pass after the EQ pass: analyses every local file whose path, size or modification
 * time changed since its last analysis, one at a time and cancellable. A file it could not read is
 * remembered and not retried until it changes. Rows are recorded every [PERSIST_EVERY] files, so a
 * long first pass survives a restart.
 */
class LocalFeaturePass(
    private val analyzer: LocalFeatureAnalyzer?,
    private val catalog: FeatureCatalog,
) {
    private val analysisLock = Mutex()

    /** Returns how many files it analysed. */
    suspend fun run(subjects: List<LoudnessSubject>): Int = analysisLock.withLock {
        val analyzer = analyzer ?: return@withLock 0
        val pending = subjects.filter { catalog.stored(it.location)?.measuredFor(it) != true }
        val started = currentTimeMillis()
        val batch = mutableListOf<StoredFeatures>()
        var analysed = 0
        for (subject in pending) {
            currentCoroutineContext().ensureActive()
            val analysis = runCatching { analyzer.analyse(subject) }
                .getOrElse { if (it is CancellationException) throw it else null }
            currentCoroutineContext().ensureActive()
            if (analysis == null) continue
            analysed++
            batch += StoredFeatures(
                location = subject.location,
                contentLength = subject.contentLength,
                fileModifiedMs = subject.fileModifiedMs,
                features = analysis.features,
                isrc = analysis.isrc,
                origin = FeatureOrigin.MEASURED,
            )
            if (batch.size >= PERSIST_EVERY) {
                catalog.record(batch.toList())
                batch.clear()
            }
        }
        catalog.record(batch)
        if (pending.isNotEmpty()) {
            PlaybackTrace.log("Features", "analysed=$analysed skipped=${pending.size - analysed} of ${subjects.size} in ${currentTimeMillis() - started} ms")
        }
        analysed
    }

    private companion object {
        const val PERSIST_EVERY = 20
    }
}
