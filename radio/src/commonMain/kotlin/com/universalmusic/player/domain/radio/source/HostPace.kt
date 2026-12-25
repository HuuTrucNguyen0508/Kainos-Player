package com.universalmusic.player.domain.radio.source

import kotlin.concurrent.Volatile
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spaces the requests to one host and keeps away from it while it asks to be left alone. Callers
 * queue in order; one that is cancelled while waiting gives its turn to the next.
 */
internal class HostPace(private val host: RadioHost, private val clock: () -> Long) {
    private val turn = Mutex()
    private var lastSentMs: Long? = null

    @Volatile
    private var closedUntilMs = 0L

    /** Throws instead of waiting out a pause longer than a lane could sit through. */
    suspend fun awaitTurn() = turn.withLock {
        while (true) {
            val now = clock()
            val closedForMs = closedUntilMs - now
            if (closedForMs > MAX_PAUSE_WAIT_MS) {
                throw RadioLookupException("$host asked to be left alone for another ${closedForMs / 1_000} s")
            }
            // A clock set back must not stretch the gap.
            val gapLeftMs = lastSentMs?.let { it + host.gapMs - now }?.coerceAtMost(host.gapMs) ?: 0
            val waitMs = maxOf(gapLeftMs, closedForMs)
            if (waitMs <= 0) break
            delay(waitMs)
        }
        lastSentMs = clock()
    }

    fun closeFor(ms: Long) {
        closedUntilMs = maxOf(closedUntilMs, clock() + ms)
    }

    private companion object {
        const val MAX_PAUSE_WAIT_MS = 2_000L
    }
}
