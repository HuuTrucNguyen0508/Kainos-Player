package com.universalmusic.player.data.sync

import com.universalmusic.player.data.feature.FeatureOrigin
import com.universalmusic.player.data.feature.FeatureSubject
import com.universalmusic.player.data.feature.StoredFeatures
import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.data.feature.Waveform
import com.universalmusic.player.data.feature.isrcOrNull
import com.universalmusic.player.data.loudness.LoudnessSubject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeatureSyncTest {
    private val waveform = Waveform.of(List(64) { it * 4 })
    private val features = TrackFeatures(128.04, 0.876, -11.234, 6.789, 4.321, List(10) { it - 4.51 }, waveform)
    private val sent = TrackFeatures(128.0, 0.88, -11.2, 6.8, 4.32, List(10) { it - 4.5 }, waveform)
    private val isrc = "USRC17607839"

    private fun subject(location: String, key: String? = null, title: String? = "Song", length: Long? = 200_000) =
        FeatureSubject(LoudnessSubject(location, 100, 200, length, contentKey = key, fileName = location.substringAfterLast('/')), title)

    private fun measured(location: String) = StoredFeatures(location, 100, 200, features, isrc, FeatureOrigin.MEASURED)

    private fun entry(name: String, key: String? = null, title: String? = "Song", length: Long? = 200_000) = FeatureSyncEntry(
        key, name, StoredFeatures.ANALYSIS_VERSION, 128.0, 0.88, -11.2, 6.8, 4.32, List(10) { it - 4.5 }, waveform.encode(), isrc,
        title = title, durationMs = length,
    )

    private fun lookup(vararg rows: StoredFeatures): (String) -> StoredFeatures? = { location -> rows.firstOrNull { it.location == location } }

    private fun import(entry: FeatureSyncEntry, subject: FeatureSubject, vararg rows: StoredFeatures) =
        importFeatures(FeatureSyncDocument("pc", listOf(entry)), listOf(subject), lookup(*rows)).singleOrNull()

    @Test fun exportCarriesOnlyThisDevicesOwnCurrentMeasurementsRounded() {
        val subjects = listOf("a", "relayed", "stale", "unreadable", "old", "absent").map { subject("/pc/$it.flac") } + subject("/x/a.flac")
        val document = exportFeatures("pc", lookup(
            measured("/pc/a.flac"),
            measured("/pc/relayed.flac").copy(origin = FeatureOrigin.SYNCED),
            measured("/pc/stale.flac").copy(contentLength = 1),
            measured("/pc/unreadable.flac").copy(features = null),
            measured("/pc/old.flac").copy(version = 0),
        ), subjects)
        assertEquals(listOf(entry("a.flac").copy(basenameUnique = false)), document.entries)
    }

    @Test fun aMeasurementThatIsNotANumberIsNotSent() {
        val row = measured("/pc/a.flac").copy(features = features.copy(energyDb = Double.NEGATIVE_INFINITY))
        assertTrue(exportFeatures("pc", lookup(row), listOf(subject("/pc/a.flac"))).entries.isEmpty())
    }

    @Test fun aRenamedCopyTakesTheAnalysisByContentKeyWhateverItsTitle() {
        assertEquals(
            StoredFeatures("content://x/renamed.flac", 100, 200, sent, isrc, FeatureOrigin.SYNCED),
            import(entry("a.flac", "lc1:a"), subject("content://x/renamed.flac", "lc1:a", title = "renamed", length = null)),
        )
    }

    @Test fun aFileNameAloneNeedsTheSameTitleAndLength() {
        // Another encode of the song: its content key differs.
        val encode = entry("a.flac", "lc1:24bit")
        val phone = "content://x/a.flac"
        assertEquals(sent, import(encode, subject(phone, "lc1:16bit", length = 200_900))?.features)
        assertEquals(sent, import(encode, subject(phone, title = "SONG!"))?.features, "case and punctuation do not matter")
        assertNull(import(encode, subject(phone, length = 201_100)), "over a second longer")
        assertNull(import(encode, subject(phone, length = null)))
        assertNull(import(encode.copy(durationMs = null), subject(phone)))
        assertNull(import(encode, subject(phone, title = "Song (Live)")))
        assertNull(import(encode, subject(phone, title = null)))
        assertNull(import(encode.copy(title = "?"), subject(phone, title = "!")), "titles of nothing but signs prove nothing")
        assertNull(import(encode.copy(basenameUnique = false), subject(phone)))
    }

    @Test fun aFileThisDeviceMeasuredItselfKeepsItsValues() {
        val changed = entry("a.flac").copy(bpm = 90.0)
        assertNull(import(changed, subject("/pc/a.flac"), measured("/pc/a.flac")))
        assertNull(import(changed, subject("/pc/a.flac"), measured("/pc/a.flac").copy(features = null)), "unreadable here stays so")
        // Its own numbers no longer describe the file, so the peer's are better until the next pass.
        assertEquals(90.0, import(changed, subject("/pc/a.flac"), measured("/pc/a.flac").copy(fileModifiedMs = 1))?.features?.bpm)
        assertEquals(90.0, import(changed, subject("/pc/a.flac"), measured("/pc/a.flac").copy(version = 0))?.features?.bpm)
    }

    @Test fun theSameAnswerTwiceChangesNothingAndANewerOneReplacesIt() {
        val first = import(entry("a.flac"), subject("/a.flac"))!!
        assertNull(import(entry("a.flac"), subject("/a.flac"), first))
        assertEquals(90.0, import(entry("a.flac").copy(bpm = 90.0), subject("/a.flac"), first)?.features?.bpm)
    }

    @Test fun aReplacedFileLosesTheValuesOfTheOldOne() {
        val old = import(entry("a.flac"), subject("/a.flac"))!!.copy(contentLength = 99)
        val cleared = import(entry("other.flac"), subject("/a.flac"), old)
        assertEquals(StoredFeatures("/a.flac", 100, 200, null, null, FeatureOrigin.SYNCED), cleared)
        assertNull(import(entry("other.flac"), subject("/a.flac"), cleared!!))
        // An unchanged file keeps them when the peer has nothing to say, as a hub that lost its data would.
        assertNull(import(entry("other.flac"), subject("/a.flac"), old.copy(contentLength = 100)))
    }

    @Test fun entriesThisBuildCannotUseAreIgnored() {
        val good = entry("a.flac", "lc1:a")
        for (bad in listOf(
            good.copy(version = 2), good.copy(waveform = "zz"), good.copy(waveform = "zz".repeat(64)), good.copy(waveform = ""),
            good.copy(bands = List(9) { 0.0 }), good.copy(bands = emptyList()), good.copy(bands = List(10) { Double.NaN }),
            good.copy(bpm = 0.0), good.copy(bpm = Double.NaN), good.copy(bpmConfidence = 1.5), good.copy(energyDb = Double.NEGATIVE_INFINITY),
        )) assertNull(import(bad, subject("/a.flac", "lc1:a")), "$bad")
        assertNull(import(good.copy(isrc = "junk"), subject("/a.flac", "lc1:a"))!!.isrc, "a bad ISRC costs only itself")
        assertNull(import(good.copy(bpm = null, bpmConfidence = 0.0), subject("/a.flac", "lc1:a"))!!.features!!.bpm)
    }

    @Test fun anIsrcIsReadHoweverTheTagSpellsIt() {
        assertEquals(isrc, isrcOrNull(" us-rc1-76-07839 "))
        for (bad in listOf(null, "", "USRC1760783", "USRC176078390", "12RC17607839", "USRC1760783X")) assertNull(isrcOrNull(bad))
    }
}
