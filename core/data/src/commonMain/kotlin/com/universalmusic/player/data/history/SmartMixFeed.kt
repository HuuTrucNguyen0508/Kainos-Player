package com.universalmusic.player.data.history

import com.universalmusic.player.domain.failure.AppFailures
import com.universalmusic.player.domain.mix.MixLibrary
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.mix.buildSmartMixes
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.localEpochDay
import com.universalmusic.player.platform.localUtcOffsetMs
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Quiet time before a rebuild, so a library loading in pieces at launch builds once. */
const val SMART_MIX_SETTLE_MS = 1_500L

/**
 * Today's Smart mixes, rebuilt on [workContext] whenever the library, hearts, Liked Songs or this
 * device's history change, and when the local day turns. Mixes live only in memory: they are never
 * stored, synced or sent anywhere, and building one makes no network call.
 */
class SmartMixFeed(
    local: Flow<List<Track>>,
    favorites: Flow<Set<String>>,
    remembered: Flow<List<Track>>,
    liked: Flow<List<Track>>,
    /** Changes after each recorded listen; only its timing is used. */
    history: Flow<PlayHistory>,
    private val readListens: suspend () -> ListenLog,
    private val clock: () -> Long,
    scope: CoroutineScope,
    day: Flow<Long> = localDays(clock),
    private val workContext: CoroutineContext = Dispatchers.Default,
) {
    private val _mixes = MutableStateFlow<List<SmartMix>>(emptyList())
    val mixes: StateFlow<List<SmartMix>> = _mixes.asStateFlow()

    private data class Sources(
        val local: List<Track>,
        val favorites: Set<String>,
        val remembered: List<Track>,
        val liked: List<Track>,
        val day: Long,
    )

    init {
        @OptIn(FlowPreview::class)
        scope.launch {
            combine(local, favorites, remembered, liked, combine(day, history) { today, _ -> today }) { files, hearts, saved, likes, today ->
                Sources(files, hearts, saved, likes, today)
            }
                .debounce(SMART_MIX_SETTLE_MS)
                .collectLatest { sources ->
                    AppFailures.reporting {
                        _mixes.value = withContext(workContext) {
                            val library = MixLibrary(sources.local, sources.favorites, sources.remembered, sources.liked, readListens())
                            buildSmartMixes(library, clock(), sources.day)
                        }
                    }
                }
        }
    }
}

private const val DAY_MS = 86_400_000L

/** The listener's local day, emitted again just after each local midnight. */
fun localDays(clock: () -> Long): Flow<Long> = flow {
    while (true) {
        val now = clock()
        val today = localEpochDay(now)
        emit(today)
        val nextMidnightUtc = (today + 1) * DAY_MS - localUtcOffsetMs(now)
        delay((nextMidnightUtc - now).coerceIn(1_000L, DAY_MS) + 1_000L)
    }
}.distinctUntilChanged()
