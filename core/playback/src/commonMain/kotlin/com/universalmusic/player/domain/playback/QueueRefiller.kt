package com.universalmusic.player.domain.playback

import com.universalmusic.player.domain.continuation.QueueContinuation
import com.universalmusic.player.domain.matching.RecordingMatch
import com.universalmusic.player.domain.matching.RecordingVerdict
import com.universalmusic.player.domain.matching.recordingFacts
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.queue.QueueController
import com.universalmusic.player.domain.radio.RadioSpec
import com.universalmusic.player.platform.PlaybackTrace
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Waits between tries after a failed batch; the last one repeats. */
private val RETRY_DELAYS_MS = listOf(5_000L, 15_000L, 60_000L)

/** A batch the listener queued by hand while it was on its way is asked for once more. */
private const val ASKS_PER_REFILL = 2

/** What the latest refill came to. */
internal enum class RefillOutcome {
    APPENDED,

    /** The continuation has nothing more and was dropped. */
    FINISHED,

    /** It could not answer and stays attached, or the refill was called off. */
    FAILED,
}

/** Refills the tail of the queue a continuation was started with. Session thread only. */
internal class QueueRefiller(
    private val queue: QueueController,
    private val scope: CoroutineScope,
    private val sessionContext: CoroutineContext,
    private val workContext: CoroutineContext,
    /** False while playback rests: nobody hears the next song then, so a failed batch is not chased. */
    private val isWanted: () -> Boolean,
    /** Records the queue or continuation change; the saved session must not keep a finished radio. */
    private val onChanged: () -> Unit,
) {
    private val _radio = MutableStateFlow<ProviderId?>(null)

    /** The radio continuing the queue, for the Queue screen; null when nothing continues it. */
    val radio: StateFlow<ProviderId?> = _radio.asStateFlow()

    private val _station = MutableStateFlow<RadioSpec?>(null)

    /**
     * The station continuing the queue, never set together with [radio]. Read from the
     * continuation only when its batch lands in the queue or on [publishStation], so a save in
     * between cannot count songs as played that the queue does not hold.
     */
    val station: StateFlow<RadioSpec?> = _station.asStateFlow()

    /** Dropped when other playback replaces the queue it was started with. */
    var continuation: QueueContinuation? = null
        private set(value) {
            field = value
            publishStation()
        }
    private var refill: Job? = null
    private var retry: Job? = null

    /** A retry came due while playback rested. */
    private var retryOwed = false
    private var failures = 0
    private var outcome = RefillOutcome.FAILED

    /** Raised whenever the answer to an earlier request must no longer reach the queue. */
    private var revision = 0L

    /**
     * One request at a time per continuation. A refresh cancels the running one, which may take a
     * moment to notice; another queue's continuation gets its own lock and never waits for it.
     */
    private var asking = Mutex()

    /** Songs a refresh removed, handed back before the next request. */
    private val owed = mutableListOf<Track>()

    /** Queue entries the station appended that have neither become current nor been moved. */
    private val unheard = mutableSetOf<String>()

    /** [queued]: the entries a restored station had appended before it was saved. */
    fun attach(continuation: QueueContinuation?, queued: List<String> = emptyList()) {
        drop()
        this.continuation = continuation
        if (_station.value != null) unheard += queued
    }

    fun drop() {
        callOff()
        asking = Mutex()
        owed.clear()
        unheard.clear()
        continuation = null
    }

    /** Captures what a remote install drops; the result attaches it again. */
    fun capture(): () -> Unit {
        val continuation = continuation
        val queued = unheard.toList()
        return { attach(continuation, queued) }
    }

    fun publishStation() {
        val spec = continuation?.station
        _station.value = spec
        _radio.value = if (spec == null) continuation?.radio else null
    }

    /** The station as the saved session keeps it, naming the entries of the live queue that are its own. */
    fun savedStation(): RadioSpec? = _station.value?.let { spec ->
        val live = queue.queue.value
        spec.copy(queued = live.items.map { it.id }.filter { it in unheard && it != live.current?.id })
    }

    /** The entry became current or the listener placed it, so a refresh must leave it alone. */
    fun release(itemId: String) {
        unheard -= itemId
    }

    /**
     * Takes back the station's own unheard entries and asks again at once. A batch asked for before
     * this never reaches the queue. The current entry is never touched.
     */
    fun refresh() {
        if (continuation == null) return
        callOff()
        val removed = queue.removeAll(unheard)
        unheard.clear()
        removed.mapTo(owed) { it.track }
        publishStation()
        trace("station refresh removed ${removed.size}; queue size=${queue.queue.value.items.size}")
        refillTail()
    }

    /**
     * Start a refill once the queue is down to the continuation's low-water mark. Under Repeat All
     * a plain continuation rests, because the queue loops; a station keeps growing the queue, so
     * the loop only closes when the station has nothing to add.
     */
    fun refillIfLow() {
        val source = continuation ?: return
        if (refill?.isActive == true) return
        val snapshot = queue.queue.value
        if (snapshot.repeat == RepeatMode.ALL && _station.value == null) return
        if (snapshot.upcoming.size > source.lowWater) return
        refillTail()
    }

    /** Playback goes on: catches up on a retry that was not worth making while it rested. */
    fun onPlaying() {
        if (retryOwed) refillIfLow()
    }

    /** True when a batch is on its way; [ask] starts a request when none is, without waiting for a retry. */
    fun expectBatch(ask: Boolean): Boolean = refill?.isActive == true || (ask && refillTail())

    /**
     * Waits for the refill that is current when it ends: one that a refresh replaced meanwhile
     * hands the wait over to its successor instead of waking the caller.
     */
    suspend fun awaitRefill(): RefillOutcome {
        while (true) {
            val current = refill ?: return RefillOutcome.FAILED
            current.join()
            if (refill === current) return outcome
        }
    }

    private fun callOff() {
        revision++
        refill?.cancel()
        retry?.cancel()
        retry = null
        retryOwed = false
        failures = 0
        outcome = RefillOutcome.FAILED
    }

    /** Ask the continuation for a batch and append it at the tail. False when there is no continuation. */
    private fun refillTail(): Boolean {
        val source = continuation ?: return false
        val asked = revision
        val turn = asking
        retry?.cancel()
        retry = null
        retryOwed = false
        refill = scope.launch(sessionContext) {
            val result = turn.withLock { fill(source, asked) }
            if (asked != revision) return@launch
            outcome = result
            if (result == RefillOutcome.FAILED) scheduleRetry() else failures = 0
        }
        return true
    }

    private suspend fun fill(source: QueueContinuation, asked: Long): RefillOutcome {
        if (owed.isNotEmpty()) {
            source.takenBack(owed.toList())
            owed.clear()
            publishStation()
        }
        repeat(ASKS_PER_REFILL) {
            val snapshot = queue.queue.value
            val batch = try {
                ask(source, snapshot)
            } catch (timeout: TimeoutCancellationException) {
                // The continuation's own deadline, unless this refill was cancelled as well.
                currentCoroutineContext().ensureActive()
                trace("continuation timed out")
                return RefillOutcome.FAILED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                trace("continuation failed: ${error.message}")
                // It may have something to say about why; there is no song in it the queue lacks.
                if (asked == revision) publishStation()
                return RefillOutcome.FAILED
            }
            if (asked != revision) {
                source.takenBack(batch)
                return RefillOutcome.FAILED
            }
            if (batch.isEmpty()) {
                trace("continuation finished")
                unheard.clear()
                continuation = null
                onChanged()
                return RefillOutcome.FINISHED
            }
            val station = source.station != null
            val fresh = if (station) batch.withoutQueuedSince(snapshot) else batch
            if (fresh.isNotEmpty()) {
                val appended = queue.appendTracks(fresh)
                if (station) appended.mapTo(unheard) { it.id }
                publishStation()
                trace("continuation appended ${fresh.size}; queue size=${queue.queue.value.items.size}")
                onChanged()
                return RefillOutcome.APPENDED
            }
        }
        return RefillOutcome.FAILED
    }

    /** An answer that arrives as the refill is cancelled goes back, or its songs would never be offered again. */
    private suspend fun ask(source: QueueContinuation, snapshot: PlaybackQueue): List<Track> {
        var answer: List<Track>? = null
        return try {
            withContext(workContext) { source.nextBatch(snapshot).also { answer = it } }
        } catch (cancelled: CancellationException) {
            answer?.let(source::takenBack)
            throw cancelled
        }
    }

    private fun scheduleRetry() {
        val waitMs = RETRY_DELAYS_MS[failures.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        failures++
        trace("next batch in ${waitMs}ms unless a song starts first")
        retry = scope.launch(sessionContext) {
            delay(waitMs)
            // Cleared first: the refill cancels a pending retry, which must not be this running one.
            retry = null
            if (isWanted()) refillIfLow() else retryOwed = true
        }
    }

    /** Drops songs the listener queued while the batch was on its way; the station could not know them. */
    private fun List<Track>.withoutQueuedSince(snapshot: PlaybackQueue): List<Track> {
        val known = snapshot.items.mapTo(mutableSetOf()) { it.id }
        val added = queue.queue.value.items.filter { it.id !in known }.map { it.track }
        return if (added.isEmpty()) this else filter { song -> added.none { it.isSameSongAs(song) } }
    }

    private fun Track.isSameSongAs(other: Track): Boolean {
        if (canonicalId == other.canonicalId) return true
        val mine = recordingFacts() ?: return false
        val theirs = other.recordingFacts() ?: return false
        return RecordingMatch.compare(mine, theirs) != RecordingVerdict.DIFFERENT
    }

    private fun trace(message: String) = PlaybackTrace.log("Session", message)
}
