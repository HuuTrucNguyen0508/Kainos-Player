package com.universalmusic.player.data.sync

import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EqualizerSyncTest {
    private val warm = EqCurve.rounded(listOf(2.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1.0, -2.0, -3.0))
    private val bright = EqCurve.rounded(listOf(-1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.0, 3.0, 3.0))
    private val mine = EqCurve.rounded(listOf(0.0, 6.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))

    private fun subject(location: String, key: String? = null) =
        LoudnessSubject(location, 100, 200, contentKey = key, fileName = location.substringAfterLast('/'))

    private fun lookup(vararg rows: StoredEq): (String) -> StoredEq? = { location -> rows.firstOrNull { it.location == location } }

    @Test fun exportCarriesOwnAnalysesAndEveryEditButNoRelayedOrStaleAuto() {
        val subjects = listOf(subject("/pc/a.flac", "lc1:a"), subject("/pc/b.flac"), subject("/pc/c.flac"), subject("/pc/d.flac"))
        val document = exportEq("pc", lookup(
            StoredEq("/pc/a.flac", 100, 200, EqOrigin.MEASURED, TrackEq(warm)),
            StoredEq("/pc/b.flac", 100, 200, EqOrigin.SYNCED, TrackEq(bright)),
            StoredEq("/pc/c.flac", 999, 200, EqOrigin.MEASURED, TrackEq(warm, mine, 50)),
            StoredEq("/pc/d.flac", 100, 200, EqOrigin.MEASURED, TrackEq(warm, null, 70)),
        ), subjects)
        assertEquals(listOf(
            EqSyncEntry("lc1:a", "a.flac", auto = warm.encode()),
            EqSyncEntry(null, "c.flac", auto = null, custom = mine.encode(), customEditedAtMs = 50),
            EqSyncEntry(null, "d.flac", auto = warm.encode(), custom = null, customEditedAtMs = 70),
        ), document.entries)
    }

    @Test fun phoneTakesThePcAutoCurveByContentKeyThenBasename() {
        val remote = EqSyncDocument("pc", listOf(
            EqSyncEntry("lc1:a", "renamed.flac", auto = warm.encode()),
            EqSyncEntry(null, "b.flac", auto = bright.encode()),
        ))
        val rows = importEq(remote, listOf(subject("content://x/a.flac", "lc1:a"), subject("content://x/b.flac")), lookup())
        assertEquals(listOf(
            StoredEq("content://x/a.flac", 100, 200, EqOrigin.SYNCED, TrackEq(warm)),
            StoredEq("content://x/b.flac", 100, 200, EqOrigin.SYNCED, TrackEq(bright)),
        ), rows)
    }

    @Test fun anotherEncodeOfTheSameFileStillGetsTheCurveByUniqueBasename() {
        val remote = EqSyncDocument("pc", listOf(EqSyncEntry("lc1:pc-24bit", "a.flac", auto = warm.encode(), custom = mine.encode(), customEditedAtMs = 9)))
        val row = importEq(remote, listOf(subject("content://x/a.flac", "lc1:phone-16bit")), lookup()).single()
        assertEquals(TrackEq(warm, mine, 9), row.eq)
    }

    @Test fun ownAnalysisIsKeptButANewerEditStillLands() {
        val own = StoredEq("/pc/a.flac", 100, 200, EqOrigin.MEASURED, TrackEq(warm, null, 10))
        val remote = EqSyncDocument("phone", listOf(EqSyncEntry(null, "a.flac", auto = bright.encode(), custom = mine.encode(), customEditedAtMs = 20)))
        assertEquals(listOf(own.copy(eq = TrackEq(warm, mine, 20))), importEq(remote, listOf(subject("/pc/a.flac")), lookup(own)))
    }

    @Test fun theNewestEditWinsAndAResetIsAnEditToo() {
        val local = StoredEq("/a.flac", 100, 200, EqOrigin.SYNCED, TrackEq(warm, mine, 30))
        val older = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", custom = bright.encode(), customEditedAtMs = 29)))
        assertTrue(importEq(older, listOf(subject("/a.flac")), lookup(local)).isEmpty())
        val reset = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", custom = null, customEditedAtMs = 31)))
        val after = importEq(reset, listOf(subject("/a.flac")), lookup(local)).single()
        assertNull(after.eq.custom)
        assertEquals(31, after.eq.customEditedAtMs)
        assertEquals(warm, after.eq.applied)
    }

    @Test fun anEditCanArriveBeforeAnyAutoCurve() {
        val remote = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", custom = mine.encode(), customEditedAtMs = 5)))
        val row = importEq(remote, listOf(subject("/a.flac")), lookup()).single()
        assertNull(row.autoOrigin)
        assertEquals(mine, row.eq.applied)
    }

    @Test fun anUnreadableCustomCurveIsIgnoredRatherThanTakenAsAReset() {
        val local = StoredEq("/a.flac", 100, 200, EqOrigin.SYNCED, TrackEq(warm, mine, 30))
        val remote = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", custom = "v9:junk", customEditedAtMs = 99)))
        assertTrue(importEq(remote, listOf(subject("/a.flac")), lookup(local)).isEmpty())
    }

    @Test fun ambiguousBasenamesAreNotMatched() {
        val remote = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", auto = warm.encode(), basenameUnique = false)))
        assertTrue(importEq(remote, listOf(subject("/x/a.flac")), lookup()).isEmpty())
        val twoHere = EqSyncDocument("pc", listOf(EqSyncEntry(null, "a.flac", auto = warm.encode())))
        assertTrue(importEq(twoHere, listOf(subject("/x/a.flac"), subject("/y/a.flac")), lookup()).isEmpty())
    }
}
