package com.universalmusic.player.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.DesktopLayoutBand.*
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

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

    @Test fun reversingIntoDetailsReturnsBothFlingsToTheList() = runTest {
        val sheet = PlayerSheetState(800f, mutableStateOf(true), this, skinTokens(Skin.FOLIO), PredictiveBackState())
        val scroll = PlayerScroll(sheet)
        scroll.onPostScroll(Offset.Zero, Offset(0f, 90f), NestedScrollSource.UserInput)
        assertEquals(Offset(0f, -90f), scroll.onPreScroll(Offset(0f, -140f), NestedScrollSource.UserInput))
        assertFalse(sheet.dragging)
        assertEquals(Velocity.Zero, scroll.onPreFling(Velocity(0f, -800f)))
        assertEquals(Velocity.Zero, scroll.onPreFling(Velocity(0f, 5000f)))
    }

    @Test fun queueSupersedesPlayerPreview() = runTest {
        val back = PredictiveBackState<String>()
        val open = mutableStateOf(true)
        val sheet = PlayerSheetState(800f, open, this, skinTokens(Skin.FOLIO), back)
        val player = sheet.preview()
        assertEquals("player", back.target)
        val queue = back.start("queue", {}, {}, {})
        player.commit()
        assertTrue(open.value)
        assertEquals("queue", back.target)
        queue.cancel()
    }

    @Test fun remeasuringDuringPreviewKeepsProgress() = runTest {
        val sheet = PlayerSheetState(800f, mutableStateOf(true), this, skinTokens(Skin.FOLIO), PredictiveBackState())
        val gesture = sheet.preview()
        gesture.update(.5f, 100)
        sheet.mini = Rect(10f, 600f, 54f, 644f)
        assertEquals(.5f, sheet.fraction)
        gesture.update(.75f, 200)
        assertEquals(.25f, sheet.fraction)
    }

    @Test fun releaseReversalResizeAndNotification() = runTest(object : MotionDurationScale {
        override val scaleFactor = 0f
    }) {
        for (skin in listOf(Skin.FOLIO, Skin.CAELESTIA)) {
            val open = mutableStateOf(false)
            fun sheet(height: Float) = PlayerSheetState(height, open, this, skinTokens(skin), PredictiveBackState())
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
            first.mini = Rect(0f, 400f, 44f, 444f)
            assertEquals(.125f, first.fraction)
            assertEquals(350f, first.translation)
            first.dispose()
            first.release(500f)
            val rotated = sheet(412f)
            assertEquals(1f, rotated.fraction)
            val old = rotated.preview()
            old.update(.75f, 100)
            assertEquals(.25f, rotated.fraction)
            rotated.settle(true)
            old.commit()
            testScheduler.runCurrent()
            assertTrue(open.value)
            assertEquals(1f, rotated.fraction)
            rotated.preview().commit()
            assertFalse(open.value)
        }
    }
}
