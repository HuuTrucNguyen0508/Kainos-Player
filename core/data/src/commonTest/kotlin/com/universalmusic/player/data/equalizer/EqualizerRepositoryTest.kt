package com.universalmusic.player.data.equalizer

import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EqualizerRepositoryTest {
    private val warm = EqCurve.rounded(listOf(2.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.0, -3.0))
    private val mine = EqCurve.rounded(listOf(0.0, 6.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))

    private class MemoryStore : EqStore {
        val saved = mutableMapOf<String, StoredEq>()
        override suspend fun readAll() = saved.values.toList()
        override suspend fun upsert(rows: List<StoredEq>) { rows.forEach { saved[it.location] = it } }
    }

    @Test fun theAppliedCurveIsTheEditThenTheAnalysisAndCacheUrisShareThePathKey() = runTest {
        val repository = EqualizerRepository(MemoryStore())
        repository.record(listOf(StoredEq("/m/a b.flac", 1, 2, EqOrigin.MEASURED, TrackEq(warm))))
        assertEquals(warm, repository.equalizerOf("file:///m/a%20b.flac"))
        repository.edit("/m/a b.flac", mine, editedAtMs = 10)
        assertEquals(mine, repository.equalizerOf("/m/a b.flac"))
        repository.edit("/m/a b.flac", null, editedAtMs = 11)
        assertEquals(warm, repository.equalizerOf("/m/a b.flac"))
        assertEquals(TrackEq(warm, null, 11), repository.stored("/m/a b.flac")?.eq)
    }

    @Test fun anAnalysisFromAnOlderSnapshotKeepsANewerEdit() = runTest {
        val repository = EqualizerRepository(null)
        val snapshot = StoredEq("/m/a.flac", 1, 2, EqOrigin.MEASURED, TrackEq())
        repository.edit("/m/a.flac", mine, editedAtMs = 5)
        repository.record(listOf(snapshot.copy(eq = TrackEq(auto = warm))))
        assertEquals(TrackEq(warm, mine, 5), repository.stored("/m/a.flac")?.eq)
    }

    @Test fun aPreviewIsHeardButNotSavedUntilTheEdit() = runTest {
        val store = MemoryStore()
        val repository = EqualizerRepository(store)
        repository.preview("/m/a.flac", mine)
        assertEquals(mine, repository.equalizerOf("/m/a.flac"))
        assertNull(store.saved["/m/a.flac"])
        repository.edit("/m/a.flac", mine, editedAtMs = 7)
        assertEquals(TrackEq(null, mine, 7), store.saved["/m/a.flac"]?.eq)
        val reloaded = EqualizerRepository(store).also { it.load() }
        assertEquals(mine, reloaded.equalizerOf("/m/a.flac"))
    }
}
