package com.universalmusic.player.domain.playback

/**
 * A failure that every track from the same provider would hit right now. Moving to the next track
 * cannot help, so playback pauses on the current entry instead of skipping, and Play tries it again.
 */
open class ProviderHoldException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * A provider refused a request because of its rate limit, and asked for longer than a start may
 * wait. Every retry restarts the limit, so playback pauses on this instead of moving to the next
 * track (which would hit the same API again).
 */
class ProviderRateLimitedException(
    message: String,
    /** The provider's Retry-After, or null when it gave none. */
    val retryAfterMs: Long?,
) : ProviderHoldException(message)

/**
 * The provider's player as a whole cannot play: signed out, not installed, or unable to reach its
 * servers. Skipping would fail the same way down the whole queue.
 */
class ProviderUnavailableException(message: String, cause: Throwable? = null) : ProviderHoldException(message, cause)

/** The rate limit behind [this] failure, looking through wrappers. */
fun Throwable.rateLimitCause(): ProviderRateLimitedException? = causes().filterIsInstance<ProviderRateLimitedException>().firstOrNull()

/** The provider-wide failure behind [this] one, looking through wrappers. */
fun Throwable.holdCause(): ProviderHoldException? = causes().filterIsInstance<ProviderHoldException>().firstOrNull()

private fun Throwable.causes(): Sequence<Throwable> =
    generateSequence(this) { it.cause.takeIf { cause -> cause !== it } }.take(MAX_CAUSE_DEPTH)

private const val MAX_CAUSE_DEPTH = 8
