package com.universalmusic.player.data.feature

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.sync.FeatureSyncDocument
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FeatureRepositoryTest {
    private val waveform = Waveform.of(List(64) { it })
    private val features = TrackFeatures(128.0, 0.9, -11.2, 6.8, 4.3, List(10) { it - 4.5 }, waveform)
    private fun row(location: String, origin: FeatureOrigin = FeatureOrigin.MEASURED) =
        StoredFeatures(location, 1, 2, features, "USRC17607839", origin)

    private class MemoryStore : FeatureStore {
        val saved = mutableMapOf<String, StoredFeatures>()
        override suspend fun readAll() = saved.values.toList()
        override suspend fun upsert(rows: List<StoredFeatures>) { rows.forEach { saved[it.location] = it } }
    }

    private fun track(provider: ProviderId, handle: PlaybackHandle, isrc: String? = null) = Track(
        "id", "Song", artists = emptyList(), isrc = isrc, sources = listOf(PlaybackSource(provider, "x", isPlayable = true, handle = handle)),
    )

    private fun subject(location: String) = FeatureSubject(LoudnessSubject(location, 1, 2, 200_000, fileName = location.substringAfterLast('/')), "Song")

    @Test fun aTrackFindsTheAnalysisOfItsLocalFile() = runTest {
        val repository = FeatureRepository(MemoryStore())
        repository.record(listOf(row("/m/a b.flac")))
        val local = track(ProviderId.LOCAL, PlaybackHandle.Url("file:///m/a%20b.flac"))
        assertEquals(features, repository.featuresOf(local))
        assertEquals("USRC17607839", repository.isrcOf(local))
        assertEquals("GBAYE0601498", repository.isrcOf(local.copy(isrc = "GB-AYE-06-01498")), "the track's own code comes first")
        assertEquals(waveform, repository.waveformOf("/m/a b.flac"))
        val spotify = track(ProviderId.SPOTIFY, PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "x"))
        assertNull(repository.featuresOf(spotify))
        assertNull(repository.isrcOf(spotify))
    }

    @Test fun anOutdatedAnalysisStillDrawsButIsNotCompared() = runTest {
        val repository = FeatureRepository(null)
        repository.record(listOf(row("/m/a.flac").copy(version = 0)))
        assertNull(repository.featuresOf(track(ProviderId.LOCAL, PlaybackHandle.Url("/m/a.flac"))))
        assertEquals(waveform, repository.waveformOf("/m/a.flac"))
    }

    @Test fun rowsSurviveARestartAndOnesRecordedWhileLoadingWin() = runTest {
        val store = MemoryStore()
        FeatureRepository(store).record(listOf(row("/m/a.flac"), row("/m/b.flac")))
        val restarted = FeatureRepository(store)
        val newer = row("/m/b.flac").copy(fileModifiedMs = 3)
        restarted.record(listOf(newer))
        restarted.load()
        assertEquals(row("/m/a.flac"), restarted.stored("/m/a.flac"))
        assertEquals(newer, restarted.stored("/m/b.flac"))
        assertEquals(newer, restarted.observe("/m/b.flac").first())
        assertNull(restarted.observe("/m/c.flac").first())
    }

    @Test fun aPhoneReceivesAndKeepsWhatThePcMeasuredAndPassesNothingOn() = runTest {
        val pc = FeatureRepository(null).also { it.record(listOf(row("/m/a.flac"), row("/m/b.flac"))) }
        val store = MemoryStore()
        val phone = FeatureRepository(store)
        val phoneFiles = listOf(subject("content://tree/a.flac"), subject("content://tree/c.flac"))
        val fromPhone = phone.export("phone", phoneFiles)
        assertEquals(FeatureSyncDocument("phone"), fromPhone)
        assertEquals(0, pc.import(fromPhone, listOf(subject("/m/a.flac"))))
        val fromPc = pc.export("pc", listOf(subject("/m/a.flac"), subject("/m/b.flac")))
        assertEquals(1, phone.import(fromPc, phoneFiles))
        assertEquals(row("content://tree/a.flac", FeatureOrigin.SYNCED), store.saved["content://tree/a.flac"])
        assertEquals(1, phone.analysedCount(phoneFiles.map { it.file }))
        assertEquals(0, phone.import(fromPc, phoneFiles))
        assertEquals(emptyList(), phone.export("phone", phoneFiles).entries)
    }
}
