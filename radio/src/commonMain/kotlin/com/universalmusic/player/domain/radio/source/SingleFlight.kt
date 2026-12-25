package com.universalmusic.player.domain.radio.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lets callers with the same question share one answer or one failure. When the caller doing the
 * asking is cancelled, one of those waiting takes over, so a lane that ran out of time does not
 * take a finder down with it.
 */
internal class SingleFlight {
    private val lock = Mutex()
    private val running = HashMap<String, CompletableDeferred<Result<Any?>?>>()

    /** One [key] always stands for one type of answer. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> join(key: String, ask: suspend () -> T): T {
        while (true) {
            val mine = CompletableDeferred<Result<Any?>?>()
            val flight = lock.withLock { running.getOrPut(key) { mine } }
            if (flight === mine) return fly(key, mine, ask)
            val shared = flight.await() ?: continue
            return shared.getOrThrow() as T
        }
    }

    private suspend fun <T> fly(key: String, flight: CompletableDeferred<Result<Any?>?>, ask: suspend () -> T): T {
        var outcome: Result<Any?>? = null
        try {
            return ask().also { outcome = Result.success(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            outcome = Result.failure(failure)
            throw failure
        } finally {
            withContext(NonCancellable) { lock.withLock { running.remove(key) } }
            flight.complete(outcome)
        }
    }
}
