package com.universalmusic.player.domain.playback

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EqualizerTest {
    private fun curve(vararg gains: Double) = EqCurve(gains.toList())

    @Test fun aCurveHasTenHalfDecibelGains() {
        assertFailsWith<IllegalArgumentException> { EqCurve(List(9) { 0.0 }) }
        assertFailsWith<IllegalArgumentException> { EqCurve(List(10) { 0.3 }) }
        assertFailsWith<IllegalArgumentException> { EqCurve(List(10) { 12.5 }) }
        assertEquals(EqCurve(listOf(0.5, -1.5, 12.0, -12.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
            EqCurve.rounded(listOf(0.3, -1.4, 30.0, -30.0, -0.1, 0.0, 0.0, 0.0, 0.0, 0.0)))
    }

    @Test fun preampTakesBackTheLargestBoostOnly() {
        assertEquals(-4.0, curve(0.0, 4.0, 1.0, 0.0, -6.0, 0.0, 0.0, 0.0, 0.0, 0.0).preampDb)
        assertEquals(0.0, curve(-1.0, -2.0, 0.0, 0.0, -6.0, 0.0, 0.0, 0.0, 0.0, 0.0).preampDb)
        assertEquals(0.0, EqCurve.Flat.preampDb)
    }

    @Test fun encodingRoundTripsAndRejectsGarbage() {
        val curve = curve(-2.0, 1.5, 0.0, -0.5, 12.0, -12.0, 3.0, 0.0, 0.0, 4.5)
        assertEquals("v1:-2,1.5,0,-0.5,12,-12,3,0,0,4.5", curve.encode())
        assertEquals(curve, EqCurve.parse(curve.encode()))
        assertNull(EqCurve.parse("-2,1.5,0,0,0,0,0,0,0,0"))
        assertNull(EqCurve.parse("v1:1,2"))
        assertNull(EqCurve.parse("v1:a,0,0,0,0,0,0,0,0,0"))
        assertNull(EqCurve.parse("v1:0.3,0,0,0,0,0,0,0,0,0"))
        assertNull(EqCurve.parse(null))
    }

    @Test fun appliedCurveIsTheCustomOneWhenSet() {
        val auto = curve(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val custom = curve(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 3.0)
        assertEquals(auto, TrackEq(auto).applied)
        assertEquals(custom, TrackEq(auto, custom, 5).applied)
        assertEquals(auto, TrackEq(auto, null, 6).applied, "A reset falls back to auto")
        assertNull(TrackEq().applied)
    }

    @Test fun aFileShapedLikeTheTargetNeedsNoCorrection() {
        assertEquals(EqCurve.Flat, AutoEq.curve(AutoEq.TARGET_DB.map { it + 37.0 }))
    }

    @Test fun brightAndDarkFilesTiltOppositeWays() {
        // 2 dB more per band upward than the target: too bright, so the top is cut and the bottom raised.
        val bright = AutoEq.curve(AutoEq.TARGET_DB.mapIndexed { band, level -> level + 2.0 * band })
        val dark = AutoEq.curve(AutoEq.TARGET_DB.mapIndexed { band, level -> level - 2.0 * band })
        assertTrue(bright.gainsDb.last() < 0 && bright.gainsDb[1] > 0, "bright: $bright")
        assertTrue(dark.gainsDb.last() > 0 && dark.gainsDb[1] < 0, "dark: $dark")
    }

    @Test fun correctionsAreHalvedSmoothedAndClamped() {
        // 1 kHz sits 12 dB low. Alignment over 125 Hz–4 kHz lifts every band 2 dB, so the raw
        // correction is +5 dB at 1 kHz and -1 dB elsewhere; smoothing spreads the +5 to its neighbours.
        val curve = AutoEq.curve(AutoEq.TARGET_DB.toMutableList().also { it[5] -= 12.0 })
        assertEquals(listOf(-1.0, -1.0, -1.0, -1.0, 0.5, 2.0, 0.5, -1.0, -1.0, -1.0), curve.gainsDb)

        val huge = AutoEq.curve(AutoEq.TARGET_DB.mapIndexed { band, level -> if (band == 0) level - 10 else if (band == 9) level + 40 else level })
        assertEquals(2.0, huge.gainsDb[0], "31 Hz boost is capped at +2 dB")
        assertEquals(-6.0, huge.gainsDb[9], "cuts stop at -6 dB")
        val dull = AutoEq.curve(AutoEq.TARGET_DB.mapIndexed { band, level -> if (band in 8..9) level - 20 else level })
        assertEquals(4.0, dull.gainsDb[9], "boosts stop at +4 dB")
    }

    @Test fun anEmptyBandIsNeverBoostedAndDoesNotPushItsNeighbour() {
        // An MP3 low-passed at 16 kHz: the top band is 60 dB below the loudest.
        val levels = AutoEq.TARGET_DB.toMutableList().also { it[9] = -60.0 }
        val curve = AutoEq.curve(levels)
        assertEquals(0.0, curve.gainsDb[9])
        assertEquals(0.0, curve.gainsDb[8])
        assertEquals(0.0, AutoEq.curve(AutoEq.TARGET_DB.toMutableList().also { it[9] = Double.NEGATIVE_INFINITY }).gainsDb[9])
        assertEquals(EqCurve.Flat, AutoEq.curve(List(10) { Double.NEGATIVE_INFINITY }))
    }

    @Test fun aPeakingFilterHitsItsGainAtTheCentreAndLeavesFarBandsAlone() {
        for (rate in listOf(44_100.0, 48_000.0, 96_000.0)) {
            for ((band, centre) in EqBands.centresHz.withIndex()) {
                val filter = PeakingEq.design(centre, 6.0, rate)
                assertEquals(6.0, filter.magnitudeDb(centre, rate), 1e-9, "band $band at $rate")
                assertTrue(abs(filter.magnitudeDb(centre / 8, rate)) < 0.4, "3 octaves below band $band at $rate")
            }
        }
        val cut = PeakingEq.design(1_000.0, -6.0, 44_100.0)
        assertEquals(-6.0, cut.magnitudeDb(1_000.0, 44_100.0), 1e-9)
        // One octave wide: about half the gain in dB at the edges of the octave.
        assertEquals(3.0, PeakingEq.design(1_000.0, 6.0, 44_100.0).magnitudeDb(1_414.2, 44_100.0), 0.6)
    }

    @Test fun aCascadeOfAFlatCurveIsTransparent() {
        val cascade = PeakingEq.cascade(EqCurve.Flat, 44_100.0)
        assertTrue(cascade.all { it == Biquad.Identity })
        for (hz in listOf(20.0, 440.0, 10_000.0)) assertEquals(0.0, cascade.sumOf { it.magnitudeDb(hz, 44_100.0) }, 1e-12)
    }

    @Test fun bandsNearNyquistAreLeftOut() {
        assertEquals(Biquad.Identity, PeakingEq.design(16_000.0, 6.0, 32_000.0))
        assertTrue(PeakingEq.design(16_000.0, 6.0, 44_100.0) != Biquad.Identity)
    }
}
