package com.universalmusic.player.data.equalizer

import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.sync.EqSyncDocument
import com.universalmusic.player.data.sync.EqSyncEntry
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
    @Test fun syncExportsAndPersistsOnlySettledEdits() = runTest {
        val store = MemoryStore()
        val repository = EqualizerRepository(store)
        val location = "/m/a.flac"
        val subjects = listOf(LoudnessSubject(location, 1, 2, fileName = "a.flac"))
        repository.edit(location, mine, 7)
        repository.preview(location, warm)

        assertEquals(mine.encode(), repository.export("desktop", subjects).entries.single().custom)
        assertEquals(1, repository.import(EqSyncDocument("phone", listOf(EqSyncEntry(fileName = "a.flac", auto = EqCurve.Flat.encode()))), subjects))
        assertEquals(TrackEq(EqCurve.Flat, mine, 7), store.saved[location]?.eq)
        assertEquals(warm, repository.equalizerOf(location))

        repository.edit(location, warm, 8)
        assertEquals(warm.encode(), repository.export("desktop", subjects).entries.single().custom)
    }

    @Test fun aLocalEditWinsOverAnImportedEditFromAFastClock() = runTest {
        val store = MemoryStore()
        val repository = EqualizerRepository(store)
        val location = "/m/a.flac"
        val subjects = listOf(LoudnessSubject(location, 1, 2, fileName = "a.flac"))
        val remote = EqSyncEntry(fileName = "a.flac", custom = warm.encode(), customEditedAtMs = 100)
        repository.import(EqSyncDocument("phone", listOf(remote)), subjects)

        repository.edit(location, mine, editedAtMs = 10)

        assertEquals(TrackEq(custom = mine, customEditedAtMs = 101), store.saved[location]?.eq)
    }

    @Test fun savesThatArriveOutOfOrderKeepTheLastLocalEdit() = runTest {
        val store = MemoryStore()
        val repository = EqualizerRepository(store)
        val location = "/m/a.flac"
        val earlier = repository.nextEditSequence()
        val later = repository.nextEditSequence()

        repository.edit(location, null, editedAtMs = 10, sequence = later)
        repository.edit(location, mine, editedAtMs = 10, sequence = earlier)

        assertEquals(TrackEq(customEditedAtMs = 10), store.saved[location]?.eq)
    }

    @Test fun peersConvergeWhenEditsHaveTheSameTimestamp() = runTest {
        val first = EqualizerRepository(MemoryStore())
        val second = EqualizerRepository(MemoryStore())
        val location = "/m/a.flac"
        val subjects = listOf(LoudnessSubject(location, 1, 2, fileName = "a.flac"))
        first.edit(location, mine, 7)
        second.edit(location, warm, 7)
        val firstExport = first.export("desktop", subjects)
        val secondExport = second.export("phone", subjects)
        first.import(secondExport, subjects)
        second.import(firstExport, subjects)
        assertEquals(first.stored(location)?.eq, second.stored(location)?.eq)
    }
}
