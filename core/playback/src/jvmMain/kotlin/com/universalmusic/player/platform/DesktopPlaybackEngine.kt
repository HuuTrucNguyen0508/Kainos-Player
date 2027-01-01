package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.playback.EngineState
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.holdCause
import com.universalmusic.player.domain.playback.PlaybackEngine
import com.universalmusic.player.domain.playback.PreparedPlayback
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.universalmusic.player.domain.playback.UnsupportedPlaybackException
import com.universalmusic.player.domain.playback.VolumeLevelling
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.LoudnessLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-process desktop playback via headless mpv (no extra window).
 * Pause / resume / seek use mpv's JSON IPC socket. This class owns the mpv process start and
 * restart decisions and routes Spotify handles to [SpotifyConnectPath].
 */
class DesktopPlaybackEngine internal constructor(
    spotify: SpotifyPlaybackController,
    private val runtime: DesktopPlaybackRuntime = SystemDesktopPlaybackRuntime,
    spotifyObserveIntervalMs: Long = SPOTIFY_OBSERVE_INTERVAL_MS,
    /** Analysed loudness of files without ReplayGain tags. */
    private val loudness: LoudnessLookup = LoudnessLookup.None,
    /** Each local file's EQ curve. */
    private val equalizer: EqualizerLookup = EqualizerLookup.None,
) : PlaybackEngine {
    internal constructor(
        spotifyStarter: suspend (String) -> Unit,
        runtime: DesktopPlaybackRuntime = SystemDesktopPlaybackRuntime,
        loudness: LoudnessLookup = LoudnessLookup.None,
        equalizer: EqualizerLookup = EqualizerLookup.None,
    ) : this(
        SpotifyPlaybackController(
            play = spotifyStarter,
            pause = {},
            resume = {},
            seekTo = {},
        ),
        runtime,
        loudness = loudness,
        equalizer = equalizer,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = DesktopTransport()
    private val slot = MpvSlot(runtime, transport.lock, scope)
    private val ticker = PositionTicker(transport, slot, runtime, scope) { spotifyPath.receiverOwnsPlaybackLocked() }
    private val spotifyPath: SpotifyConnectPath = SpotifyConnectPath(spotify, transport, ticker, scope, spotifyObserveIntervalMs)
    private val gapless = GaplessBoundary(transport, slot, ticker, runtime, scope, loudness, equalizer) {
        val handle = transport.handle as? PlaybackHandle.Url ?: return@GaplessBoundary
        ticker.hold(transport.current.positionMs)
        seekRestartLocked(handle, transport.current)?.let(::launchRestart)
    }
    override val state: StateFlow<EngineState> = transport.state
    override val supportsGapless: Boolean get() = runtime.supportsEvents
    override fun configureGapless(enabled: Boolean) = gapless.configure(enabled)

    override fun prepareNext(next: PreparedPlayback?) = gapless.prepareNext(next)

    override fun configureLevelling(enabled: Boolean) {
        synchronized(transport.lock) {
            if (transport.levellingEnabled == enabled) return
            transport.levellingEnabled = enabled
            refreshLevelFiltersLocked(force = true)
            if (transport.current.levelling != null) {
                transport.publish(transport.current.copy(levelling = transport.levellingLocked()))
            }
        }
    }

    override fun configureEqualizer(enabled: Boolean) {
        synchronized(transport.lock) {
            if (transport.equalizerEnabled == enabled) return
            transport.equalizerEnabled = enabled
            refreshLevelFiltersLocked(force = true)
        }
    }

    override fun refreshEqualizer() = synchronized(transport.lock) {
        refreshLevelFiltersLocked(force = false)
    }

    /** Resolve the decoder's file inside the IPC queue. The reported track may still be audible in the output buffer. */
    private fun refreshLevelFiltersLocked(force: Boolean) {
        val active = slot.active ?: return
        slot.enqueueLocked {
            if (!slot.isActive(active)) return@enqueueLocked
            val path = if (active.gapless) runtime.readProperty("path", active.socket) else null
            val (decoding, filter) = synchronized(transport.lock) {
                if (slot.active !== active) return@enqueueLocked
                val reported = (transport.handle as? PlaybackHandle.Url)?.url?.takeIf(::isLocalMediaUrl)
                    ?: return@enqueueLocked
                val decoding = gapless.decodingSuccessorLocked(active, path)
                val url = decoding?.prepared?.handle?.url ?: reported
                if (path != null && path != mpvMediaArgument(url)) return@enqueueLocked
                val curve = equalizer.equalizerOf(url)
                val previous = if (decoding == null) transport.eq else decoding.eq
                if (decoding == null) transport.eq = curve else decoding.eq = curve
                val gain = if (decoding == null) transport.replayGain else decoding.replayGain
                decoding to if (force || (curve != previous && transport.equalizerEnabled)) {
                    levellingFilter(transport.levellingEnabled, gain, curve.takeIf { transport.equalizerEnabled }, transport.sampleRateHz)
                } else null
            }
            if (filter != null) slot.sendIfActive(active, levellingCommand(filter))
            gapless.refreshSuccessor(active, decoding, force)
        }
    }

    private var seekSequence = 0L
    @Volatile
    private var volumePercent: Int = 100
    private val shutdownHook = if (runtime === SystemDesktopPlaybackRuntime) {
        Thread({ shutdown() }, "kainos-mpv-shutdown").also(Runtime.getRuntime()::addShutdownHook)
    } else {
        null
    }

    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        try {
            playInternal(handle, quality, playGeneration)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            val hold = failure.holdCause()
            synchronized(transport.lock) {
                if (transport.activeGeneration == playGeneration) {
                    transport.publish(
                        transport.current.copy(status = EngineStatus.FAILED, error = (hold ?: failure).message, failureHoldsEntry = hold != null),
                    )
                }
            }
            throw failure
        }
    }

    private suspend fun playInternal(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        val token = synchronized(transport.lock) {
            val retry = transport.current.status == EngineStatus.FAILED && transport.current.retryAtPositionMs != null &&
                (transport.handle as? PlaybackHandle.Url)?.url == (handle as? PlaybackHandle.Url)?.url
            gapless.adoptGenerationLocked(playGeneration, keepPrepared = retry)
            transport.activeGeneration = playGeneration
            transport.invalidatePendingStartLocked()
            ticker.cancelLocked()
            spotifyPath.cancelReceiverLocked()
            if (!slot.stopLocked()) {
                transport.publish(EngineState(
                    status = EngineStatus.FAILED,
                    error = "Previous player did not terminate",
                ))
                error("Previous player did not terminate")
            }
            transport.handle = handle
            transport.quality = quality
            transport.replayGain = null
            transport.eq = null
            transport.userPaused = false
            spotifyPath.resetPauseStateLocked()
            slot.epoch++
            ticker.hold((handle as? PlaybackHandle.Url)?.startPositionMs ?: 0)
            transport.publish(EngineState(status = EngineStatus.BUFFERING))
            transport.requestToken
        }
        when (handle) {
            is PlaybackHandle.Url -> startUrl(handle.url, startSeconds = handle.startPositionMs / 1000.0, token = token)
            is PlaybackHandle.ProviderPlayback -> {
                if (handle.provider != ProviderId.SPOTIFY) {
                    throw UnsupportedPlaybackException(
                        "${handle.provider.displayName} does not provide a supported Linux playback mechanism.",
                    )
                }
                spotifyPath.start(handle, token)
            }
        }
    }

    override fun pause() {
        if (transport.spotifyIsActive()) {
            spotifyPath.pause()
            return
        }
        synchronized(transport.lock) {
            if (transport.current.status != EngineStatus.PLAYING &&
                transport.current.status != EngineStatus.BUFFERING
            ) {
                return
            }
            transport.invalidatePendingStartLocked()
            ticker.hold(transport.current.positionMs)
            ticker.cancelLocked()
            transport.userPaused = true
            slot.epoch++
            val active = slot.active
            // Publish PAUSED now so the caller (UI / MPRIS) never waits on mpv; the IPC runs on the
            // FIFO worker and falls back to killing the process if mpv does not acknowledge.
            transport.publish(transport.current.copy(status = EngineStatus.PAUSED, error = null))
            if (active != null) {
                slot.enqueueLocked {
                    if (slot.sendIfActive(active, """["set_property","pause",true]""")) return@enqueueLocked
                    synchronized(transport.lock) {
                        // Only act if this process is still ours and the user still wants it paused.
                        if (slot.active !== active || !transport.userPaused) return@synchronized
                        if (slot.stopLocked()) {
                            transport.publish(transport.current.copy(outputFormat = null))
                        } else {
                            transport.publish(transport.current.copy(
                                status = EngineStatus.FAILED,
                                error = "Player could not be paused or stopped",
                            ))
                        }
                    }
                }
            }
        }
    }

    override fun resume() {
        if (transport.spotifyIsActive()) {
            spotifyPath.resume()
            return
        }
        val restart = synchronized(transport.lock) {
            val current = transport.current
            val restartingPaused = current.status == EngineStatus.BUFFERING && transport.userPaused
            if (current.status != EngineStatus.PAUSED && !restartingPaused) return
            transport.userPaused = false
            val epoch = ++slot.epoch
            if (restartingPaused) {
                // Supersede the in-flight seek restart, which would otherwise finish paused.
                return@synchronized resumeRestartLocked(current) ?: return
            }
            val active = slot.active
            if (active?.process?.isAlive == true) {
                // Optimistically resume so a quick pause() after resume() is honoured; if mpv does
                // not acknowledge, the worker falls back to the restart path below.
                ticker.markRunning()
                transport.publish(current.copy(status = EngineStatus.PLAYING, error = null))
                ticker.startLocked()
                slot.enqueueLocked {
                    if (slot.sendIfActive(active, """["set_property","pause",false]""")) return@enqueueLocked
                    val fallback = synchronized(transport.lock) {
                        if (slot.epoch != epoch || slot.active !== active) return@enqueueLocked
                        ticker.cancelLocked()
                        resumeRestartLocked(transport.current)
                    } ?: return@enqueueLocked
                    launchRestart(fallback)
                }
                return
            }
            resumeRestartLocked(current) ?: return
        }
        launchRestart(restart)
    }

    private fun resumeRestartLocked(current: EngineState): Restart? {
        if (!slot.stopLocked()) {
            transport.publish(current.copy(
                status = EngineStatus.FAILED,
                error = "Player did not terminate before resume",
            ))
            return null
        }
        val handle = transport.handle ?: return null
        transport.invalidatePendingStartLocked()
        transport.publish(current.copy(status = EngineStatus.BUFFERING, error = null, outputFormat = null))
        return Restart(handle, transport.quality, ticker.anchorMs / 1000.0, transport.requestToken, EngineStatus.PLAYING)
    }

    private fun launchRestart(restart: Restart) {
        scope.launch {
            when (val handle = restart.handle) {
                is PlaybackHandle.Url -> startUrl(
                    url = handle.url,
                    startSeconds = restart.startSeconds,
                    token = restart.token,
                    targetStatus = restart.targetStatus,
                    restart = true,
                )
                is PlaybackHandle.ProviderPlayback -> play(handle, restart.quality)
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        if (transport.spotifyIsActive()) {
            spotifyPath.seekTo(positionMs)
            return
        }
        val restart = synchronized(transport.lock) {
            ticker.anchor(positionMs.coerceAtLeast(0))
            val current = transport.current
            transport.publish(current.copy(positionMs = ticker.anchorMs))
            val handle = transport.handle
            if (handle !is PlaybackHandle.Url) return
            slot.epoch++
            val seekId = ++seekSequence
            val active = slot.active
            gapless.keepCrossingPreparedLocked(active)
            if (active?.process?.isAlive == true) {
                val seconds = ticker.anchorMs / 1000.0
                slot.enqueueLocked {
                    if (synchronized(transport.lock) { seekSequence != seekId || transport.handle !== handle || slot.active !== active }) return@enqueueLocked
                    val ok = if (active.gapless) gapless.seek(active, handle, seconds) else
                        slot.sendIfActive(active, """["set_property","time-pos",$seconds]""")
                    val fallback = synchronized(transport.lock) {
                        // A newer transport command (or track) owns the state now.
                        if (seekSequence != seekId || transport.handle !== handle || slot.active !== active) return@enqueueLocked
                        if (ok) {
                            if (transport.current.status == EngineStatus.PLAYING) {
                                ticker.markRunning()
                            }
                            return@enqueueLocked
                        }
                        seekRestartLocked(handle, transport.current)
                    } ?: return@enqueueLocked
                    launchRestart(fallback)
                }
                return
            }
            seekRestartLocked(handle, current) ?: return
        }
        launchRestart(restart)
    }

    private fun seekRestartLocked(handle: PlaybackHandle.Url, current: EngineState): Restart? {
        if (current.status != EngineStatus.PLAYING && current.status != EngineStatus.PAUSED) return null
        if (!slot.stopLocked()) {
            transport.publish(current.copy(
                status = EngineStatus.FAILED,
                error = "Player did not terminate before seek",
            ))
            return null
        }
        transport.invalidatePendingStartLocked()
        val targetStatus = current.status
        transport.userPaused = targetStatus == EngineStatus.PAUSED
        transport.publish(transport.current.copy(status = EngineStatus.BUFFERING, outputFormat = null))
        return Restart(handle, transport.quality, ticker.anchorMs / 1000.0, transport.requestToken, targetStatus)
    }

    override fun stopForTransition() {
        synchronized(transport.lock) {
            // The receiver has already stopped after its end-of-queue reset. A Web API pause
            // here races the following play and can leave Connect reporting paused at zero.
            if (spotifyPath.receiverEndedTrackLocked()) return
        }
        stop()
    }

    override fun stop() {
        val pauseSpotify = synchronized(transport.lock) {
            transport.spotifyIsActive() && !spotifyPath.receiverEndedTrackLocked()
        }
        synchronized(transport.lock) {
            transport.invalidatePendingStartLocked()
            transport.userPaused = false
            spotifyPath.resetPauseStateLocked()
            slot.epoch++
            ticker.cancelLocked()
            spotifyPath.cancelReconcileLocked()
            spotifyPath.cancelReceiverLocked()
            if (!slot.stopLocked()) {
                transport.publish(transport.current.copy(
                    status = EngineStatus.FAILED,
                    error = "Player did not terminate",
                ))
                return
            }
            gapless.clearPreparedLocked()
            ticker.hold(0)
            transport.handle = null
            transport.quality = null
            transport.publish(EngineState())
        }
        if (pauseSpotify) spotifyPath.pauseAfterStop()
    }

    override fun setVolume(volume: Float) {
        spotifyPath.setVolume(volume)
        val percent = (volume.coerceIn(0f, 1f) * 100).toInt()
        volumePercent = percent
        synchronized(transport.lock) {
            val active = slot.active ?: return
            slot.enqueueLocked { slot.sendIfActive(active, """["set_property","volume",$percent]""") }
        }
    }

    private suspend fun startUrl(
        url: String,
        startSeconds: Double,
        token: Long,
        targetStatus: EngineStatus = EngineStatus.PLAYING,
        /** The same file again after a seek or resume fallback: it keeps the gain it had, album gain included. */
        restart: Boolean = false,
    ) {
        if (runtime === SystemDesktopPlaybackRuntime) DesktopPlaybackWarmup.playbackRequested()
        val mpv = runtime.findOnPath("mpv")
            ?: throw UnsupportedPlaybackException("Install mpv for in-app local playback on Linux.")
        val suppliedDuration = synchronized(transport.lock) {
            if (token != transport.requestToken) return
            (transport.handle as? PlaybackHandle.Url)?.takeIf { it.url == url }?.durationMs
        }
        // A local file's own duration beats the scanned one and its tags carry ReplayGain. A stream
        // has neither to offer: ffprobe on it is a network fetch that held mpv back up to 5 s.
        val local = isLocalMediaUrl(url)
        val (durationMs, replayGain, sampleRateHz) = coroutineScope {
            val sampleRate = if (local) async(Dispatchers.IO) { runInterruptible { runtime.probeSampleRateHz(url) } } else null
            val replayGain = if (local) async(Dispatchers.IO) { runInterruptible { runtime.probeReplayGain(url) } } else null
            val durationMs = if (!local && suppliedDuration != null) suppliedDuration
                else runInterruptible(Dispatchers.IO) { runtime.probeDurationMs(url) } ?: suppliedDuration
            Triple(durationMs, replayGain?.await(), sampleRate?.await())
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        // Only local files get the filter, so levelling never claims gain on a stream.
        val levelled = local
        val analysed = if (levelled) loudness.loudnessOf(url) else null
        var filterAtLaunch = ""
        val active = synchronized(transport.lock) {
            if (token != transport.requestToken) return
            if (!restart || transport.replayGain == null) {
                transport.replayGain = VolumeLevelling.choose(replayGain, analysed)
            }
            transport.eq = if (levelled) equalizer.equalizerOf(url) else null
            transport.sampleRateHz = sampleRateHz ?: transport.quality?.sampleRateHz?.takeIf { it > 0 }
            filterAtLaunch = transport.levelFilterLocked()
            val seamless = gapless.canJoin(url)
            val warm = if (seamless && runtime === SystemDesktopPlaybackRuntime) DesktopPlaybackWarmup.take() else null
            val socket = warm?.second ?: runtime.createIpcPath()
            val command = buildList {
                add(mpv)
                addAll(MPV_APP_ARGS)
                add(if (seamless) "--idle=yes" else "--idle=no")
                if (seamless) {
                    add("--gapless-audio=no")
                    add("--prefetch-playlist=yes")
                }
                add("--keep-open=no")
                add("--volume=$volumePercent")
                // A gapless process may be the prewarmed one, so it gets the filter over IPC before loadfile.
                if (levelled && !seamless) add("--af-append=$filterAtLaunch")
                add("--input-ipc-server=$socket")
                if (targetStatus == EngineStatus.PAUSED) add("--pause")
                if (startSeconds > 0 && !seamless) add("--start=$startSeconds")
                if (!seamless) add(mpvMediaArgument(url))
            }
            val process = try {
                warm?.first ?: runtime.startProcess(command)
            } catch (error: Throwable) {
                runtime.deleteIpcPath(socket)
                throw error
            }
            ActiveProcess(process, socket, seamless).also { slot.active = it }
        }
        watchProcess(active, durationMs)
        // Once mpv is launched, finish publishing its state even if the caller is cancelled
        // (matches the previous blocking behaviour); socket I/O never runs under the lock.
        val pauseAcknowledged = withContext(NonCancellable + Dispatchers.IO) {
            runtime.waitForIpc(active.socket)
            val needsIpc = synchronized(transport.lock) {
                if (token != transport.requestToken || slot.active !== active) return@withContext false
                if (targetStatus == EngineStatus.PAUSED) transport.userPaused = true
                startSeconds > 0 || targetStatus == EngineStatus.PAUSED
            }
            if (active.gapless) {
                try {
                    slot.sendIfActive(active, """["set_property","volume",$volumePercent]""")
                    // In the IPC FIFO, so a toggle made meanwhile lands after this, not before.
                    if (levelled) slot.awaitIpc {
                        slot.sendIfActive(active, levellingCommand(synchronized(transport.lock) { transport.levelFilterLocked() }))
                    }
                    if (targetStatus == EngineStatus.PAUSED) {
                        check(slot.sendIfActive(active, """["set_property","pause",true]"""))
                    }
                    if (!watchEvents(active)) return@withContext false
                    check(slot.awaitIpc {
                        // Named: mpv 0.38 put an index before the options, and older mpv rejects it positionally.
                        val id = runtime.loadEntry(
                            """{"name":"loadfile","url":${Json.encodeToString(mpvMediaArgument(url))},"flags":"replace","options":{"start":"$startSeconds"}}""",
                            active.socket,
                        )
                        synchronized(transport.lock) { active.playlist.entryId = id }
                        id != null
                    })
                } catch (failure: IllegalStateException) {
                    synchronized(transport.lock) {
                        // A newer play or stop superseded this request, so its failure means nothing.
                        if (token != transport.requestToken) return@withContext false
                        if (slot.active === active && active.process.isAlive) throw failure
                        // The watcher stays quiet while paused, so nothing else ends this request.
                        // Clearing the process keeps startUrl's final publish from overwriting this.
                        slot.active = null
                        ticker.cancelLocked()
                        transport.publish(transport.current.copy(
                            status = EngineStatus.FAILED,
                            retryAtPositionMs = transport.current.positionMs,
                            error = "Player process failed",
                        ))
                    }
                    return@withContext false
                }
            }
            if (!active.gapless && runtime.supportsEvents) {
                // A stream needs no playlist events. A missing observer must not fail playback.
                runCatching { watchEvents(active) }
            }
            if (levelled && !active.gapless) slot.awaitIpc {
                // A toggle or edit that raced the launch could not reach mpv before its socket existed.
                val filter = synchronized(transport.lock) { transport.levelFilterLocked() }
                if (filter != filterAtLaunch) slot.sendIfActive(active, levellingCommand(filter))
            }
            if (!needsIpc) return@withContext true
            slot.awaitIpc {
                targetStatus != EngineStatus.PAUSED ||
                    slot.sendIfActive(active, """["set_property","pause",true]""")
            }
        }
        synchronized(transport.lock) {
            if (token != transport.requestToken || slot.active !== active) return
            if (targetStatus == EngineStatus.PAUSED) {
                transport.userPaused = true
                if (!pauseAcknowledged) {
                    if (!slot.stopLocked()) {
                        transport.publish(EngineState(
                            status = EngineStatus.FAILED,
                            positionMs = ticker.anchorMs,
                            durationMs = durationMs,
                            error = "Player could not be paused or stopped",
                        ))
                        return
                    }
                }
            } else {
                transport.userPaused = false
            }
            ticker.markRunning()
            transport.publish(EngineState(
                status = targetStatus,
                positionMs = ticker.anchorMs,
                durationMs = durationMs,
                levelling = transport.levellingLocked(),
                outputFormat = transport.current.outputFormat.takeIf { slot.active === active },
            ))
            if (targetStatus == EngineStatus.PLAYING) ticker.startLocked()
            gapless.reprepareLocked()
        }
    }

    private fun watchEvents(active: ActiveProcess): Boolean {
        val events = runtime.openEvents(active.socket) ?: error("mpv event connection unavailable")
        synchronized(transport.lock) {
            if (slot.active !== active) {
                events.close()
                return false
            }
            active.events = events
        }
        scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val line = events.readLine() ?: break
                    val event = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue
                    synchronized(transport.lock) {
                        if (slot.active !== active) return@launch
                        if ((event["event"] as? JsonPrimitive)?.content == "property-change" &&
                            (event["name"] as? JsonPrimitive)?.content == "audio-out-params"
                        ) {
                            transport.publish(transport.current.copy(outputFormat = mpvOutputFormat(event["data"])))
                        } else if (active.gapless) {
                            slot.enqueueLocked { gapless.onEvent(active, event) }
                        }
                    }
                }
            } catch (_: Exception) {
                // Closing the channel during stop wakes this blocking reader.
            } finally {
                runCatching { events.close() }
                synchronized(transport.lock) {
                    if (slot.active === active && active.process.isAlive) {
                        val current = transport.current
                        transport.publish(if (active.gapless) current.copy(status = EngineStatus.FAILED,
                            retryAtPositionMs = current.positionMs, error = "Player event connection lost")
                        else current.copy(outputFormat = null))
                    }
                }
            }
        }
        return true
    }

    private fun watchProcess(active: ActiveProcess, durationMs: Long?) {
        scope.launch(Dispatchers.IO) {
            val code = runCatching { active.process.waitFor() }.getOrNull()
            runtime.deleteIpcPath(active.socket)
            synchronized(transport.lock) {
                if (slot.active !== active) return@synchronized
                slot.active = null
                gapless.keepCrossingPreparedAfterExitLocked(active)
                if (transport.userPaused) {
                    transport.publish(transport.current.copy(outputFormat = null))
                    return@synchronized
                }
                val position = transport.current.positionMs
                val truncated = code == 0 && mpvEndedEarly(position, if (active.gapless) transport.current.durationMs else durationMs)
                transport.publish(if (code == 0 && !truncated) {
                    transport.current.copy(
                        status = EngineStatus.ENDED,
                        positionMs = durationMs ?: transport.current.positionMs,
                    )
                } else {
                    transport.current.copy(
                        status = EngineStatus.FAILED,
                        positionMs = position,
                        retryAtPositionMs = position.takeIf { truncated || active.gapless },
                        error = if (truncated) "Stream ended before the track finished" else
                            code?.let { "Player exited with $it" } ?: "Player process failed",
                    )
                })
                ticker.cancelLocked()
            }
        }
    }

    private companion object {
        const val SPOTIFY_OBSERVE_INTERVAL_MS = 4_000L
    }

    private fun shutdown() {
        synchronized(transport.lock) {
            transport.invalidatePendingStartLocked()
            ticker.cancelLocked()
            spotifyPath.cancelReconcileLocked()
            spotifyPath.cancelReceiverLocked()
            slot.stopLocked()
        }
    }

    private data class Restart(
        val handle: PlaybackHandle,
        val quality: AudioQuality?,
        val startSeconds: Double,
        val token: Long,
        val targetStatus: EngineStatus,
    )
}
