package com.universalmusic.player.domain.radio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** How one call to a service ended. */
internal sealed interface Reply<out T> {
    data class Answer<T>(val value: T) : Reply<T>

    /** It could not say, which is not the same as having nothing. */
    data class Failure(val cause: Exception) : Reply<Nothing>
}

/**
 * Asks a service without depending on it to stop when told: some extractors block a thread deep
 * inside an HTTP call, and waiting for that would hold the batch far past its deadline. When this
 * coroutine is cancelled or times out, the call is cancelled too and left to wind down by itself.
 */
internal suspend fun <T> askAbandonably(ask: suspend () -> T): Reply<T> {
    val call = CoroutineScope(currentCoroutineContext().minusKey(Job)).async { ask() }
    return try {
        Reply.Answer(call.await())
    } catch (cancelled: CancellationException) {
        // Ours when this coroutine was cancelled; otherwise a timeout inside the service, which is its failure.
        currentCoroutineContext().ensureActive()
        Reply.Failure(cancelled)
    } catch (failure: Exception) {
        Reply.Failure(failure)
    } finally {
        call.cancel()
    }
}
