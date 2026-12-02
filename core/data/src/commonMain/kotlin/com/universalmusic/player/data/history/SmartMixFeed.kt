package com.universalmusic.player.data.history

import com.universalmusic.player.domain.failure.AppFailures
import com.universalmusic.player.domain.mix.MixLibrary
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.mix.buildSmartMixes
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.localEpochDay
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/** Quiet time before a rebuild, so a library loading in pieces at launch builds once. */
const val SMART_MIX_SETTLE_MS = 1_500L

/** Longest a change waits while the library keeps changing, as it does through a cover or content-key pass. */
const val SMART_MIX_MAX_WAIT_MS = 10_000L

/**
 * Today's Smart mixes, rebuilt on [workContext] whenever the library, hearts, Liked Songs or this
 * device's history change, at local midnight and at hourly ticks so songs can finish resting.
 * Mixes live only in memory, and building one makes no network call.
 */
class SmartMixFeed(
    local: Flow<List<Track>>,
    favorites: Flow<Set<String>>,
    remembered: Flow<List<Track>>,
    liked: Flow<List<Track>>,
    /** Emits after each recorded listen; history is read again only then. */
    history: Flow<PlayHistory>,
    private val readListens: suspend () -> ListenLog,
    private val clock: () -> Long,
    scope: CoroutineScope,
    day: Flow<Long> = mixRebuildDays(clock),
    private val workContext: CoroutineContext = Dispatchers.Default,
) {
    private val _mixes = MutableStateFlow<List<SmartMix>?>(null)

    /** Null until the first build ends, so Home can tell "no mixes" from "not built yet". */
    val mixes: StateFlow<List<SmartMix>?> = _mixes.asStateFlow()

    private data class Sources(
        val local: List<Track>,
        val favorites: Set<String>,
        val remembered: List<Track>,
        val liked: List<Track>,
        val history: PlayHistory,
        val day: Long,
    )

    /** The listens read for one [PlayHistory] emission, so a heart or a rescan builds from memory. */
    private var log: Pair<PlayHistory, ListenLog>? = null

    init {
        scope.launch {
            combine(local, favorites, remembered, liked, combine(history, day, ::Pair)) { files, hearts, saved, likes, (played, today) ->
                Sources(files, hearts, saved, likes, played, today)
            }
                .settle(SMART_MIX_SETTLE_MS, SMART_MIX_MAX_WAIT_MS)
                .collectLatest { sources ->
                    var built: List<SmartMix>? = null
                    AppFailures.reporting {
                        built = withContext(workContext) {
                            val listens = log?.takeIf { it.first === sources.history }?.second
                                ?: readListens().also { log = sources.history to it }
                            val library = MixLibrary(sources.local, sources.favorites, sources.remembered, sources.liked, listens)
                            buildSmartMixes(library, clock(), sources.day)
                        }
                    }
                    // A failed build keeps the last mixes, and still ends the wait for the first.
                    _mixes.value = built ?: _mixes.value.orEmpty()
                }
        }
    }
}

/**
 * The latest value once [quietMs] pass without another, or once [maxWaitMs] pass since the first
 * value still waiting, so a source that never goes quiet cannot hold every change back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T : Any> Flow<T>.settle(quietMs: Long, maxWaitMs: Long): Flow<T> = channelFlow {
    val updates = produce(capacity = Channel.CONFLATED) { collect { send(it) } }
    while (true) {
        var latest = updates.receiveCatching().getOrNull() ?: return@channelFlow
        var open = true
        val deadline = launch { delay(maxWaitMs) }
        while (open && deadline.isActive) {
            select {
                updates.onReceiveCatching { result -> result.getOrNull()?.let { latest = it } ?: run { open = false } }
                deadline.onJoin {}
                onTimeout(quietMs) { deadline.cancel() }
            }
        }
        deadline.cancel()
        send(latest)
        if (!open) return@channelFlow
    }
}

/** How often the feed reads the wall clock. */
const val LOCAL_DAY_POLL_MS = 5 * 60_000L
private const val MIX_REFRESH_HOUR_MS = 60 * 60_000L

private data class MixClock(val day: Long, val hour: Long)

/**
 * The listener's local day, emitted again within [LOCAL_DAY_POLL_MS] of each local midnight. It
 * polls the wall clock instead of sleeping until midnight: a sleep runs on a monotonic clock that
 * stops while the device is suspended, and its length goes stale when daylight saving shifts.
 */
fun localDays(clock: () -> Long): Flow<Long> = mixRebuildDays(clock).distinctUntilChanged()

/** Re-emits the same local day at each hourly tick so the feed checks for songs off their rest. */
private fun mixRebuildDays(clock: () -> Long): Flow<Long> = flow {
    while (true) {
        val now = clock()
        emit(MixClock(localEpochDay(now), now / MIX_REFRESH_HOUR_MS))
        delay(LOCAL_DAY_POLL_MS)
    }
}.distinctUntilChanged().map { it.day }
