package com.universalmusic.player.ui

import androidx.compose.runtime.mutableStateOf
import com.universalmusic.player.ui.DesktopLayoutBand.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSheetTest {
    @Test fun onlyAndroidUsesTouchThrough1199() {
        val widths = listOf(839, 840, 1199, 1200)
        assertEquals(listOf(Narrow, Narrow, Narrow, Wide), widths.map { playerLayoutBand(it.dp, true) })
        assertEquals(listOf(Narrow, Standard, Standard, Wide), widths.map { playerLayoutBand(it.dp, false) })
    }

    @Test fun timedBackCancelsOrCommitsOnceEvenWithNoProgress() {
        val back = PredictiveBackState<String>()
        val commits = mutableListOf<Float>()
        val cancels = mutableListOf<Float>()
        fun start() = back.start("player", {}, cancels::add, commits::add)
        val gesture = start()
        gesture.update(.5f, 20)
        gesture.update(.25f, 70)
        gesture.cancel()
        gesture.commit()
        assertEquals(listOf(-5f), cancels)
        val plain = start()
        plain.commit()
        plain.commit()
        assertEquals(listOf(0f), commits)
        val old = start()
        old.update(.1f, 10)
        back.invalidate()
        val latest = start()
        old.commit()
        latest.update(.25f, 100)
        latest.update(.5f, 200)
        latest.commit()
        assertEquals(listOf(0f, 2.5f), commits)
    }

    @Test fun releaseReversalResizeAndNotification() = runTest(object : MotionDurationScale {
        override val scaleFactor = 0f
    }) {
        val open = mutableStateOf(false)
        fun sheet(height: Float) = PlayerSheetState(height, open, this, skinTokens(Skin.FOLIO))
        val first = sheet(800f)
        first.move(-500f)
        first.move(100f)
        assertEquals(.5f, first.fraction)
        first.release(400f)
        testScheduler.runCurrent()
        assertEquals(0f, first.fraction)
        first.move(-400f)
        first.release(-400f)
        testScheduler.runCurrent()
        assertEquals(1f, first.fraction)
        first.move(700f)
        first.dispose()
        first.release(500f)
        val rotated = sheet(412f)
        assertEquals(1f, rotated.fraction)
        val back = PredictiveBackState<String>()
        val old = rotated.preview(back, "player")
        old.update(.75f, 100)
        assertEquals(.25f, rotated.fraction)
        back.invalidate()
        rotated.settle(true)
        old.commit()
        testScheduler.runCurrent()
        assertTrue(open.value)
        assertEquals(1f, rotated.fraction)
        rotated.preview(back, "player").commit()
        assertFalse(open.value)
    }
}
