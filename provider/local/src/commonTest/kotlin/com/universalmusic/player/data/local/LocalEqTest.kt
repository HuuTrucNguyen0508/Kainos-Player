package com.universalmusic.player.data.local

import com.universalmusic.player.data.equalizer.EqCatalog
import com.universalmusic.player.data.equalizer.EqOrigin
import com.universalmusic.player.data.equalizer.StoredEq
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.domain.playback.AutoEq
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.TrackEq
import kotlinx.coroutines.test.runTest
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalEqTest {
    private fun sine(hz: Double, seconds: Double = 2.0, rate: Int = 44_100) =
        FloatArray((seconds * rate).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test fun aSineLandsInItsOwnOctaveBand() {
        for ((band, hz) in listOf(1 to 60.0, 5 to 1_000.0, 8 to 9_000.0)) {
            val spectrum = OctaveSpectrum(44_100)
            // Fed in uneven chunks, as a pipe delivers it.
            sine(hz).toList().chunked(1_234).forEach { spectrum.add(it.toFloatArray()) }
            val levels = spectrum.bandLevelsDb()!!
            val loudest = levels.indexOf(levels.max())
            assertEquals(band, loudest, "$hz Hz: $levels")
            // 4096 points at 44.1 kHz resolve 10.8 Hz, so a low tone's window reaches its neighbour band.
            levels.forEachIndexed { index, level ->
                if (index != band) assertTrue(level < levels[band] - if (kotlin.math.abs(index - band) == 1) 15 else 40, "$hz Hz leaks: $levels")
            }
        }
    }

    @Test fun whiteNoiseRisesThreeDecibelsPerOctave() {
        val random = Random(7)
        val spectrum = OctaveSpectrum(44_100)
        spectrum.add(FloatArray(44_100 * 5) { random.nextFloat() - 0.5f })
        val levels = spectrum.bandLevelsDb()!!
        for (band in 3..8) assertEquals(3.01, levels[band] - levels[band - 1], 0.5, "band $band: $levels")
    }

    @Test fun silenceAndTooLittleAudioHaveNoLevels() {
        assertNull(OctaveSpectrum(44_100).also { it.add(FloatArray(100_000)) }.bandLevelsDb())
        assertNull(OctaveSpectrum(44_100).also { it.add(sine(1_000.0, seconds = 0.05)) }.bandLevelsDb())
    }

    private class Catalog : EqCatalog {
        val rows = mutableMapOf<String, StoredEq>()
        override fun equalizerOf(location: String) = rows[location]?.eq?.applied
        override fun stored(location: String) = rows[location]
        override suspend fun record(rows: List<StoredEq>) { rows.forEach { this.rows[it.location] = it } }
    }

    @Test fun thePassAnalysesOnlyNewOrChangedFilesAndKeepsEdits() = runTest {
        val mine = EqCurve.rounded(listOf(0.0, 6.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        val catalog = Catalog()
        val unchanged = LoudnessSubject("/m/same.flac", 10, 20)
        val changed = LoudnessSubject("/m/changed.flac", 11, 21)
        val broken = LoudnessSubject("/m/broken.flac", 1, 1)
        catalog.rows[unchanged.location] = StoredEq(unchanged.location, 10, 20, EqOrigin.MEASURED, TrackEq(EqCurve.Flat))
        catalog.rows[changed.location] = StoredEq(changed.location, 11, 1, EqOrigin.MEASURED, TrackEq(EqCurve.Flat, mine, 3))
        val asked = mutableListOf<String>()
        val bright = AutoEq.TARGET_DB.mapIndexed { band, level -> level + 2.0 * band }
        val pass = LocalEqPass({ subject -> asked += subject.location; if (subject == broken) null else bright }, catalog)

        assertEquals(2, pass.run(listOf(unchanged, changed, broken)))
        assertEquals(listOf(changed.location, broken.location), asked)
        val reanalysed = catalog.rows.getValue(changed.location)
        assertEquals(AutoEq.curve(bright), reanalysed.eq.auto)
        assertEquals(mine, reanalysed.eq.custom, "a re-analysis keeps the user's curve")
        assertTrue(reanalysed.measuredFor(changed))
        assertNull(catalog.rows.getValue(broken.location).eq.auto)
        assertEquals(0, pass.run(listOf(unchanged, changed, broken)), "an unreadable file waits until it changes")
    }
}
