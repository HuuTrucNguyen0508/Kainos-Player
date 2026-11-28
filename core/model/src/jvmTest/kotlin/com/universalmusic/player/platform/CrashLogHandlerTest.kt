package com.universalmusic.player.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class CrashLogHandlerTest {
    @Test fun aGuardThatThrowsStillForwardsTheOriginalFailure() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val forwarded = mutableListOf<Throwable>()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, error -> forwarded += error }
            installUncaughtExceptionGuard { _, _ -> error("the guard itself failed") }
            val failure = IllegalStateException("worker failure")
            val thread = Thread({ throw failure }, "player-queue-1")
            thread.start()
            thread.join()
            assertEquals(listOf<Throwable>(failure), forwarded)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }
}
