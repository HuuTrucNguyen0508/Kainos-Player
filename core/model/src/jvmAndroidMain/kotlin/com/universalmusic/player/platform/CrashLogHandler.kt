package com.universalmusic.player.platform

internal fun enableCrashLogging() = configureCrashHandler { logCrashes = true }

/**
 * Installs or replaces the one guard that decides whether a failure reaches crash logging. There is
 * a single owner (the librespot worker guard); a second caller would replace it.
 */
fun installUncaughtExceptionGuard(guard: (Thread, Throwable) -> Boolean) =
    configureCrashHandler { this.guard = guard }

private fun configureCrashHandler(configure: CrashLogHandler.() -> Unit) {
    synchronized(CrashLogHandler::class.java) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is CrashLogHandler) {
            current.configure()
        } else {
            Thread.setDefaultUncaughtExceptionHandler(CrashLogHandler(current).apply(configure))
        }
    }
}

private class CrashLogHandler(private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    @Volatile var logCrashes = false
    @Volatile var guard: ((Thread, Throwable) -> Boolean)? = null

    override fun uncaughtException(thread: Thread, cause: Throwable) {
        // A guard that fails must not lose the original failure.
        if (runCatching { guard?.invoke(thread, cause) }.getOrDefault(false) == true) return
        if (logCrashes) {
            logCrash(thread.name, cause)
            forwardLoggedCrash(previous, thread, cause)
        } else {
            previous?.uncaughtException(thread, cause)
        }
    }
}
