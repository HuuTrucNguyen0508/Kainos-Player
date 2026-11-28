package com.universalmusic.player.domain.playback

import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackPreferences
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.ResolvedPlayback
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSessionFallbackTest {
    @Test
    fun aRateLimitDuringResolutionHoldsTheCurrentEntry() = runTest {
        val resolver = object : SourceResolver {
            override suspend fun resolve(track: Track, preferences: PlaybackPreferences): ResolvedPlayback {
                throw ProviderRateLimitedException("Spotify rate limited", 120_000)
            }
        }
        val session = PlayerSession(RecordingEngine {}, resolver, backgroundScope)
        session.play(listOf(track("One", "Artist", provider = ProviderId.SPOTIFY), track("Two", "Artist", provider = ProviderId.SPOTIFY)))
        runCurrent()
        assertEquals("One", session.nowPlaying.value.track?.title)
        assertFalse(session.nowPlaying.value.isPlaying)
        assertTrue(session.nowPlaying.value.error.orEmpty().contains("paused"))
    }

    @Test
    fun truncatedStreamResolvesAgainAtItsPositionOnlyOnce() = runTest {
        var calls = 0
        val engine = RecordingEngine { calls++ }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(track("Stream", "Artist", provider = ProviderId.SAMPLE))
        runCurrent()
        engine.state.value = engine.state.value.copy(status = EngineStatus.FAILED, retryAtPositionMs = 420)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(420, engine.state.value.positionMs)
        engine.state.value = engine.state.value.copy(status = EngineStatus.FAILED, retryAtPositionMs = 420)
        runCurrent()
        assertEquals(2, calls)
    }

    @Test
    fun playRetriesAfterFailureOnLastItem() = runTest {
        var calls = 0
        val engine = RecordingEngine { if (++calls == 1) error("start failed") }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(track("Last", "Artist", provider = ProviderId.SAMPLE))
        runCurrent()
        session.playTransport()
        runCurrent()
        assertEquals(2, calls)
        assertTrue(session.nowPlaying.value.isPlaying)
    }

    @Test
    fun rateLimitedStartPausesOnThatTrackInsteadOfSkippingOnward() = runTest {
        val started = mutableListOf<String>()
        var limited = true
        val engine = RecordingEngine { handle ->
            val id = (handle as PlaybackHandle.ProviderPlayback).trackId
            started += id
            if (limited) {
                // Engines may wrap the provider's failure.
                throw IllegalStateException(
                    "Spotify Connect playback failed",
                    ProviderRateLimitedException("Spotify Connect playback was rate limited by Spotify.", 120_000),
                )
            }
        }
        val queue = listOf("One", "Two", "Three").map { track(it, "Artist", provider = ProviderId.SPOTIFY) }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(queue)
        runCurrent()

        val first = (queue.first().sources.single().handle as PlaybackHandle.ProviderPlayback).trackId
        assertEquals(listOf(first), started, "a rate limit must not move on and hit the API for the next track")
        val now = session.nowPlaying.value
        assertEquals(queue.first().canonicalId, now.track?.canonicalId)
        assertFalse(now.isPlaying)
        assertFalse(now.buffering)
        assertTrue(now.error.orEmpty().contains("rate limited"), now.error)
        assertTrue(now.error.orEmpty().contains("paused"), now.error)

        limited = false
        session.playTransport()
        runCurrent()
        assertEquals(listOf(first, first), started)
        assertTrue(session.nowPlaying.value.isPlaying)
    }

    @Test
    fun aReceiverThatCannotPlayPausesOnThatTrackInsteadOfDrainingTheQueue() = runTest {
        val started = mutableListOf<String>()
        var signedOut = true
        val engine = RecordingEngine { handle ->
            started += (handle as PlaybackHandle.ProviderPlayback).trackId
            if (signedOut) {
                throw IllegalStateException(
                    "Spotify Connect playback failed",
                    ProviderUnavailableException("Spotify in-app playback needs a one-time librespot sign-in."),
                )
            }
        }
        val queue = listOf("One", "Two", "Three").map { track(it, "Artist", provider = ProviderId.SPOTIFY) }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(queue)
        runCurrent()

        assertEquals(1, started.size, "every Spotify track would fail the same way")
        val now = session.nowPlaying.value
        assertEquals(queue.first().canonicalId, now.track?.canonicalId)
        assertFalse(now.isPlaying)
        assertTrue(now.error.orEmpty().contains("sign-in"), now.error)
        assertTrue(now.error.orEmpty().contains("paused"), now.error)

        signedOut = false
        session.playTransport()
        runCurrent()
        assertEquals(listOf(started.first(), started.first()), started)
        assertTrue(session.nowPlaying.value.isPlaying)
    }

    @Test
    fun anEngineReportingAProviderHoldAsFailedStateKeepsTheEntry() = runTest {
        val engine = StateFirstFailingEngine(holds = true)
        val queue = listOf("One", "Two").map { track(it, "Artist", provider = ProviderId.SPOTIFY) }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(queue)
        runCurrent()

        assertEquals(1, engine.started.size, "every Spotify track would fail the same way")
        assertEquals(queue.first().canonicalId, session.nowPlaying.value.track?.canonicalId)
        assertFalse(session.nowPlaying.value.isPlaying)
        assertTrue(session.nowPlaying.value.error.orEmpty().contains("paused"), session.nowPlaying.value.error)
    }

    @Test
    fun anEngineReportingOneTracksFailureAsFailedStateStillSkips() = runTest {
        val engine = StateFirstFailingEngine(holds = false)
        val queue = listOf("One", "Two").map { track(it, "Artist", provider = ProviderId.SPOTIFY) }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(queue)
        runCurrent()

        assertEquals(2, engine.started.size)
        assertEquals(queue.last().canonicalId, session.nowPlaying.value.track?.canonicalId)
    }

    @Test
    fun aHeldSpotifyFailureReportedBothWaysStartsTheFallbackSourceOnce() = runTest {
        // The Android engine both publishes FAILED and throws; the fallback must still start only once.
        val started = mutableListOf<ProviderId>()
        lateinit var engine: RecordingEngine
        engine = RecordingEngine { handle ->
            val provider = (handle as? PlaybackHandle.ProviderPlayback)?.provider ?: ProviderId.YOUTUBE_MUSIC
            started += provider
            if (provider == ProviderId.SPOTIFY) {
                val reason = "Spotify in-app playback needs a one-time librespot sign-in."
                engine.state.value = engine.state.value.copy(status = EngineStatus.FAILED, error = reason, failureHoldsEntry = true)
                throw ProviderUnavailableException(reason)
            }
        }
        val session = PlayerSession(
            engine = engine,
            resolver = DefaultSourceResolver(),
            scope = backgroundScope,
            initialPreferences = PlaybackPreferences(preferredProvider = ProviderId.SPOTIFY),
        )
        val combined = track("Song", "Artist", provider = ProviderId.SPOTIFY).let { spotify ->
            spotify.copy(sources = spotify.sources + track("Song", "Artist", provider = ProviderId.YOUTUBE_MUSIC, bitrate = 256).sources)
        }

        session.play(listOf(combined, track("Next", "Artist", provider = ProviderId.SPOTIFY)))
        runCurrent()

        assertEquals(listOf(ProviderId.SPOTIFY, ProviderId.YOUTUBE_MUSIC), started)
        assertEquals(ProviderId.YOUTUBE_MUSIC, session.nowPlaying.value.resolved?.source?.provider)
        assertTrue(session.nowPlaying.value.isPlaying)
    }

    @Test
    fun otherStartFailuresStillSkipToTheNextTrack() = runTest {
        val started = mutableListOf<String>()
        val engine = RecordingEngine { handle ->
            val id = (handle as PlaybackHandle.ProviderPlayback).trackId
            started += id
            if (started.size == 1) error("Spotify Connect playback failed (500)")
        }
        val queue = listOf("One", "Two").map { track(it, "Artist", provider = ProviderId.SPOTIFY) }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(queue)
        runCurrent()

        assertEquals(2, started.size)
        assertEquals(queue.last().canonicalId, session.nowPlaying.value.track?.canonicalId)
    }

    @Test
    fun pauseDuringRebufferKeepsTheLoadedTrackAndPosition() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.playAwait(track("Song", "Artist", provider = ProviderId.SAMPLE))
        engine.state.value = engine.state.value.copy(status = EngineStatus.BUFFERING, positionMs = 420)
        runCurrent()
        session.pauseTransport()
        runCurrent()
        assertEquals(EngineStatus.PAUSED, engine.state.value.status)
        assertEquals(420, engine.state.value.positionMs)
        session.playTransport()
        runCurrent()
        assertEquals(420, engine.state.value.positionMs)
    }

    @Test
    fun pauseWhileResolvingCancelsPendingPlayback() = runTest {
        var resolutions = 0
        val resolver = object : SourceResolver {
            override suspend fun resolve(track: Track, preferences: PlaybackPreferences): ResolvedPlayback {
                resolutions++
                awaitCancellation()
            }
        }
        val session = PlayerSession(RecordingEngine {}, resolver, backgroundScope)
        session.play(track("Loading", "Artist", provider = ProviderId.SAMPLE))
        runCurrent()
        session.togglePlayPause()
        runCurrent()

        assertEquals(1, resolutions)
        assertEquals(false, session.nowPlaying.value.buffering)
        assertEquals(false, session.nowPlaying.value.isPlaying)
    }

    @Test
    fun selectingUnplayableTrackStopsPreviousAudio() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.playAwait(track("Old", "Artist", provider = ProviderId.SAMPLE))
        assertEquals(EngineStatus.PLAYING, engine.state.value.status)

        session.play(track("Unavailable", "Artist", provider = ProviderId.SAMPLE).copy(sources = emptyList()))
        runCurrent()

        assertEquals(EngineStatus.IDLE, engine.state.value.status)
        assertNotNull(session.nowPlaying.value.error)
        assertEquals(null, session.nowPlaying.value.resolved)
    }

    @Test
    fun replacingLoadingTrackDoesNotStartItsFallback() = runTest {
        val attempts = mutableListOf<PlaybackHandle>()
        val old = track("Old", "Artist", provider = ProviderId.SPOTIFY).let {
            it.copy(sources = it.sources + track("Old", "Artist", provider = ProviderId.YOUTUBE_MUSIC).sources)
        }
        val latest = track("Latest", "Artist", provider = ProviderId.SAMPLE)
        val engine = object : PlaybackEngine by RecordingEngine({}) {
            override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
                attempts += handle
                if (handle == old.sources.first().handle) awaitCancellation()
            }
        }
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope,
            initialPreferences = PlaybackPreferences(preferredProvider = ProviderId.SPOTIFY))
        session.play(old)
        runCurrent()
        session.play(latest)
        runCurrent()

        assertEquals(listOf(old.sources.first().handle, latest.sources.single().handle), attempts)
        assertEquals(latest.canonicalId, session.nowPlaying.value.track?.canonicalId)
    }

    @Test
    fun fallsBackWhenPreferredSourceFailsToStart() = runTest {
        val failing = ProviderId.SPOTIFY
        val engine = RecordingEngine { handle ->
            if (handle is PlaybackHandle.ProviderPlayback && handle.provider == failing) {
                error("spotify connect unavailable")
            }
        }
        val session = PlayerSession(
            engine = engine,
            resolver = DefaultSourceResolver(),
            scope = backgroundScope,
            initialPreferences = PlaybackPreferences(preferredProvider = ProviderId.SPOTIFY),
        )
        val combined = track("Song", "Artist", provider = ProviderId.SPOTIFY).let { spotify ->
            val youtube = track("Song", "Artist", provider = ProviderId.YOUTUBE_MUSIC, bitrate = 256)
            spotify.copy(sources = spotify.sources + youtube.sources)
        }

        session.playAwait(combined)

        assertEquals(ProviderId.YOUTUBE_MUSIC, session.nowPlaying.value.resolved?.source?.provider)
        assertNotNull(session.nowPlaying.value.fallback)
        assertEquals(ProviderId.SPOTIFY, session.nowPlaying.value.fallback?.from)
    }

    @Test
    fun playQueueIndexKeepsExistingQueue() = runTest {
        val engine = RecordingEngine { }
        val session = PlayerSession(
            engine = engine,
            resolver = DefaultSourceResolver(),
            scope = backgroundScope,
        )
        val first = track("One", "A", provider = ProviderId.SAMPLE)
        val second = track("Two", "B", provider = ProviderId.SAMPLE)
        session.play(listOf(first, second), startIndex = 0)
        val idsAfterPlay = session.queueState.value.items.map { it.id }
        session.playQueueIndex(1)

        assertEquals(idsAfterPlay, session.queueState.value.items.map { it.id })
        assertEquals(2, session.queueState.value.items.size)
        assertEquals("Two", session.queueState.value.current?.track?.title)
    }

    @Test
    fun engineFailureKeepsConcreteErrorWhenNoFallbackExists() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.playAwait(track("Song", "Artist", provider = ProviderId.SPOTIFY))
        assertEquals(EngineStatus.PLAYING, engine.state.value.status)

        engine.state.value = EngineState(
            status = EngineStatus.FAILED,
            error = "Spotify Connect playback failed (404): No active device found",
            playGeneration = engine.state.value.playGeneration,
        )
        runCurrent()

        assertEquals(
            "Spotify Connect playback failed (404): No active device found",
            session.nowPlaying.value.error,
        )
    }

    @Test
    fun terminalFailureAdvancesToNextQueueItem() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(
            listOf(
                track("Broken", "Artist", provider = ProviderId.SPOTIFY),
                track("Next", "Artist", provider = ProviderId.SAMPLE),
            ),
            startIndex = 0,
        )
        runCurrent()
        assertEquals("Broken", session.nowPlaying.value.track?.title)

        engine.state.value = EngineState(
            status = EngineStatus.FAILED,
            error = "playback failed",
            playGeneration = engine.state.value.playGeneration,
        )
        runCurrent()

        assertEquals("Next", session.nowPlaying.value.track?.title)
        assertEquals(true, session.nowPlaying.value.isPlaying || session.nowPlaying.value.buffering ||
            session.nowPlaying.value.resolved != null)
    }

    @Test
    fun resolveFailureAdvancesWhenQueueHasNext() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(
            listOf(
                track("Empty", "Artist", provider = ProviderId.SAMPLE).copy(sources = emptyList()),
                track("Alive", "Artist", provider = ProviderId.SAMPLE),
            ),
            startIndex = 0,
        )
        runCurrent()

        assertEquals("Alive", session.nowPlaying.value.track?.title)
    }

    @Test
    fun repeatAllWithEveryTrackDeadStopsInsteadOfCycling() = runTest {
        var resolutions = 0
        val resolver = object : SourceResolver {
            val delegate = DefaultSourceResolver()
            override suspend fun resolve(track: Track, preferences: PlaybackPreferences): ResolvedPlayback {
                resolutions++
                return delegate.resolve(track, preferences)
            }
        }
        val session = PlayerSession(RecordingEngine {}, resolver, backgroundScope)
        session.cycleRepeat() // OFF -> ALL
        session.play(
            listOf(
                track("Dead one", "Artist", provider = ProviderId.SAMPLE).copy(sources = emptyList()),
                track("Dead two", "Artist", provider = ProviderId.SAMPLE).copy(sources = emptyList()),
            ),
            startIndex = 0,
        )
        runCurrent()

        assertEquals(2, resolutions, "each dead entry is tried once per unsuccessful pass")
        assertFalse(session.nowPlaying.value.buffering)
        assertFalse(session.nowPlaying.value.isPlaying)
        assertNotNull(session.nowPlaying.value.error)
    }

    @Test
    fun repeatOneDeadTrackSkipsToHealthySuccessor() = runTest {
        val session = PlayerSession(RecordingEngine {}, DefaultSourceResolver(), backgroundScope)
        session.cycleRepeat() // OFF -> ALL
        session.cycleRepeat() // ALL -> ONE
        session.play(
            listOf(
                track("Dead", "Artist", provider = ProviderId.SAMPLE).copy(sources = emptyList()),
                track("Alive", "Artist", provider = ProviderId.SAMPLE),
            ),
            startIndex = 0,
        )
        runCurrent()

        assertEquals("Alive", session.nowPlaying.value.track?.title)
        assertTrue(session.nowPlaying.value.isPlaying)
    }

    @Test
    fun removingFinalCurrentItemStopsOnPredecessor() = runTest {
        val engine = RecordingEngine {}
        val session = PlayerSession(engine, DefaultSourceResolver(), backgroundScope)
        session.play(
            listOf(
                track("First", "Artist", provider = ProviderId.SAMPLE),
                track("Last", "Artist", provider = ProviderId.SAMPLE),
            ),
            startIndex = 1,
        )
        runCurrent()
        assertEquals("Last", session.nowPlaying.value.track?.title)

        session.removeFromQueue(session.queueState.value.current!!.id)
        runCurrent()

        assertEquals("First", session.nowPlaying.value.track?.title)
        assertFalse(session.nowPlaying.value.isPlaying)
        assertEquals(EngineStatus.IDLE, engine.state.value.status)
    }

    @Test
    fun syncFavoriteOnlyTouchesTheCurrentTrack() = runTest {
        val session = PlayerSession(RecordingEngine {}, DefaultSourceResolver(), backgroundScope)
        val current = track("Current", "Artist", provider = ProviderId.SAMPLE)
        val other = track("Other", "Artist", provider = ProviderId.SAMPLE)
        session.play(listOf(current, other), startIndex = 0)
        runCurrent()

        session.syncFavorite(other.canonicalId, favorite = true)
        assertFalse(session.nowPlaying.value.favorite)

        session.syncFavorite(current.canonicalId, favorite = true)
        assertTrue(session.nowPlaying.value.favorite)

        session.syncFavorite(current.canonicalId, favorite = false)
        assertFalse(session.nowPlaying.value.favorite)
    }
}

private class RecordingEngine(
    private val onPlay: (PlaybackHandle) -> Unit,
) : PlaybackEngine {
    override val state = MutableStateFlow(EngineState())
    private var activePlayGeneration: Long = 0L

    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        activePlayGeneration = playGeneration
        state.value = EngineState(status = EngineStatus.BUFFERING, playGeneration = playGeneration)
        onPlay(handle)
        state.value = EngineState(
            status = EngineStatus.PLAYING,
            durationMs = 1000,
            playGeneration = playGeneration,
        )
    }

    override fun pause() {
        state.value = state.value.copy(status = EngineStatus.PAUSED, playGeneration = activePlayGeneration)
    }

    override fun resume() {
        state.value = state.value.copy(status = EngineStatus.PLAYING, playGeneration = activePlayGeneration)
    }

    override fun seekTo(positionMs: Long) {
        state.value = state.value.copy(positionMs = positionMs, playGeneration = activePlayGeneration)
    }

    override fun stop() {
        state.value = EngineState(playGeneration = activePlayGeneration)
    }

    override fun setVolume(volume: Float) = Unit
}

@Suppress("unused")
private fun unusedTrack(): Track = track("x", "y", provider = ProviderId.SAMPLE)

/**
 * Like the Android engine: a failed start is published as FAILED state, which the session sees
 * before play() returns. Here play() never returns, so only the state path can move the session.
 */
private class StateFirstFailingEngine(private val holds: Boolean) : PlaybackEngine {
    override val state = MutableStateFlow(EngineState())
    val started = mutableListOf<String>()

    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        started += (handle as PlaybackHandle.ProviderPlayback).trackId
        state.value = EngineState(
            status = EngineStatus.FAILED,
            error = if (holds) "Could not reach Spotify's in-app playback servers." else "Spotify track is unavailable",
            failureHoldsEntry = holds,
            playGeneration = playGeneration,
        )
        awaitCancellation()
    }

    override fun pause() = Unit
    override fun resume() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun stop() { state.value = EngineState(playGeneration = state.value.playGeneration) }
    override fun setVolume(volume: Float) = Unit
}
