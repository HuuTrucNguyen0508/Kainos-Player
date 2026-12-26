package com.universalmusic.player.data.local

import com.universalmusic.player.data.feature.FeatureCatalog
import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.loudness.LoudnessSubject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalFeaturePassTest {
    private val features = TrackFeatures(120.0, 0.9, -12.0, 6.0, 3.0, List(10) { 0.0 }, Waveform.of(List(64) { it }))

    private class Catalog : FeatureCatalog {
        val rows = mutableMapOf<String, StoredFeatures>()
        var writes = 0
        override fun stored(location: String) = rows[location]
        override suspend fun record(rows: List<StoredFeatures>) {
            if (rows.isNotEmpty()) writes++
            rows.forEach { this.rows[it.location] = it }
        }
    }

    private fun subject(name: String, modified: Long = 20) = LoudnessSubject("/m/$name.flac", 10, modified)
    private fun row(subject: LoudnessSubject, origin: FeatureOrigin = FeatureOrigin.MEASURED, version: Int = StoredFeatures.ANALYSIS_VERSION) =
        StoredFeatures(subject.location, subject.contentLength, subject.fileModifiedMs, features, null, origin, version)

    @Test fun onlyNewChangedSyncedAndOutdatedFilesAreAnalysed() = runTest {
        val catalog = Catalog()
        val same = subject("same"); val changed = subject("changed"); val synced = subject("synced"); val old = subject("old"); val new = subject("new")
        catalog.record(listOf(row(same), row(changed).copy(fileModifiedMs = 1), row(synced, FeatureOrigin.SYNCED), row(old, version = 0)))
        val asked = mutableListOf<LoudnessSubject>()
        val pass = LocalFeaturePass({ asked += it; LocalFeatureAnalysis(features, "USRC17607839") }, catalog)
        val all = listOf(same, changed, synced, old, new)
        assertEquals(4, pass.run(all))
        assertEquals(listOf(changed, synced, old, new), asked)
        assertEquals(row(synced).copy(isrc = "USRC17607839"), catalog.rows[synced.location])
        assertEquals(0, pass.run(all))
    }

    @Test fun anUnreadableFileWaitsUntilItChangesButOneThatCouldNotBeTriedIsAskedAgain() = runTest {
        val catalog = Catalog()
        val broken = subject("broken"); val away = subject("away"); val failing = subject("failing")
        val asked = mutableListOf<LoudnessSubject>()
        val pass = LocalFeaturePass({
            asked += it
            when (it.location) {
                away.location -> null
                failing.location -> error("no memory for a child process")
                else -> LocalFeatureAnalysis(null, null)
            }
        }, catalog)
        assertEquals(1, pass.run(listOf(broken, away, failing)))
        assertNull(catalog.rows.getValue(broken.location).features)
        assertEquals(setOf(broken.location), catalog.rows.keys)
        asked.clear()
        pass.run(listOf(broken, away, failing))
        assertEquals(listOf(away, failing), asked)
        asked.clear()
        pass.run(listOf(subject("broken", modified = 21)))
        assertEquals(1, asked.size)
    }

    @Test fun aLongPassKeepsWhatItFinishedWhenItIsCancelled() = runTest {
        val catalog = Catalog()
        val reached = CompletableDeferred<Unit>()
        val files = List(30) { subject("$it") }
        val pass = LocalFeaturePass({
            if (it == files[25]) { reached.complete(Unit); awaitCancellation() }
            LocalFeatureAnalysis(features, null)
        }, catalog)
        val job = launch { pass.run(files) }
        reached.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(20, catalog.rows.size)
    }

    @Test fun cancellationInsideTheAnalyzerIsNotAResult() = runTest {
        val catalog = Catalog()
        val result = runCatching { LocalFeaturePass({ throw CancellationException("stop") }, catalog).run(listOf(subject("a"))) }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(catalog.rows.isEmpty())
    }

    @Test fun aDeviceWithoutAnAnalyzerDoesNothing() = runTest {
        val catalog = Catalog()
        assertEquals(0, LocalFeaturePass(null, catalog).run(listOf(subject("a"))))
        assertEquals(0, catalog.writes)
    }
}
