package com.universalmusic.player.platform

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Keeps Android's default handler from killing the app over an uncaught librespot player worker
 * failure. Kainos owns the queue, so failures in follow-up work for a finished or replaced entry
 * only need a trace line. A released AudioTrack or any other worker failure calls
 * [onPlayerWorkerDied] so the host rebuilds the receiver before its next load.
 *
 * The guard requires both a player worker name and a librespot stack frame in the error or its
 * causes. Other failures go to the previous handler.
 */
internal fun installLibrespotStaleTaskGuard(onPlayerWorkerDied: () -> Unit = {}) {
    installUncaughtExceptionGuard { thread, error ->
        val name = thread.name
        val isPlayerWorker = name.startsWith("player-queue-") ||
            name.startsWith("player-session-") || name.startsWith("player-audio-sink")
        if (!isPlayerWorker || !error.isRecoverableLibrespotFailure()) return@installUncaughtExceptionGuard false

        when {
            error.isEndOfContextAdvance() ->
                PlaybackTrace.log("Librespot", "end of context: librespot's own advance failed; Kainos loads the next track")
            error.isStaleMetadataEnrichment() ->
                PlaybackTrace.log("Librespot", "end of context: librespot tried to enrich metadata after the track ended")
            error.isClosedSessionLoadRetry() ->
                PlaybackTrace.log("Librespot", "closed session: librespot's load retry was rejected; Kainos already moved on")
            error.isClosedStreamRead() ->
                PlaybackTrace.log("Librespot", "decoder read an already closed stream")
            error.isStaleCrossfadeMetadataLoad() ->
                PlaybackTrace.log("Librespot", "queue preload requested crossfade metadata after the context changed")
            error.isReleasedAudioTrack() -> {
                PlaybackTrace.log("Librespot", "audio sink stopped a released AudioTrack after a PANIC; the receiver is rebuilt before the next track")
                onPlayerWorkerDied()
            }
            else -> {
                PlaybackTrace.failure("Librespot", "$name died: rebuilding the receiver before the next load", error)
                onPlayerWorkerDied()
            }
        }
        true
    }
}

private fun Throwable.isRecoverableLibrespotFailure(): Boolean {
    if (this is VirtualMachineError) return false
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var hasLibrespotFrame = false
    var error: Throwable? = this
    while (error != null && seen.add(error)) {
        if (error is VirtualMachineError) return false
        if (!hasLibrespotFrame) hasLibrespotFrame = error.stackTrace.any { it.className.startsWith("xyz.gianlu.librespot.") }
        error = error.cause
    }
    return hasLibrespotFrame
}

private fun Throwable.isEndOfContextAdvance(): Boolean =
    this is IllegalStateException &&
        message.orEmpty().startsWith("Cannot set output for PlayerQueueEntry") &&
        hasFrame(PLAYER_SESSION) { it == "advance" } &&
        hasFrame(PLAYER_SESSION) { it == "playbackEnded" }

private fun Throwable.isStaleMetadataEnrichment(): Boolean =
    this is UnsupportedOperationException &&
        hasFrame("com.google.protobuf.MapField") { it == "ensureMutable" } &&
        hasFrame("com.spotify.connectstate.Player\$ProvidedTrack\$Builder") { it == "putMetadata" } &&
        hasFrame(STATE_WRAPPER) { it == "enrichWithMetadata" } &&
        hasFrame(PLAYER_SESSION) { it == "advance" } &&
        hasFrame(PLAYER_SESSION) { it == "playbackEnded" } &&
        hasFrame(PLAYER_QUEUE_ENTRY) { it == "run" }

/** A running executor would accept the task, so a rejection names a shut-down queue. */
private fun Throwable.isClosedSessionLoadRetry(): Boolean =
    this is java.util.concurrent.RejectedExecutionException &&
        message.orEmpty().startsWith("Task PlayerQueueEntry") &&
        !message.orEmpty().contains("[Running") &&
        hasFrame(PLAYER_QUEUE) { it == "swap" } &&
        hasFrame(PLAYER_SESSION) { it.contains("loadingError") }

private fun Throwable.isClosedStreamRead(): Boolean =
    this is NullPointerException &&
        hasFrame("xyz.gianlu.librespot.audio.AbsChunkedInputStream") { it == "read" } &&
        hasFrame("xyz.gianlu.librespot.audio.decoders.VorbisDecoder") { it == "readInternal" } &&
        hasFrame("xyz.gianlu.librespot.player.decoders.Decoder") { it == "writeSomeTo" } &&
        hasFrame(PLAYER_QUEUE_ENTRY) { it == "run" }

private fun Throwable.isStaleCrossfadeMetadataLoad(): Boolean =
    this is IndexOutOfBoundsException &&
        hasFrame("java.util.ArrayList") { it == "get" } &&
        hasFrame(STATE_WRAPPER) { it == "getCurrentTrack" } &&
        hasFrame(STATE_WRAPPER) { it == "metadataFor" } &&
        hasFrame(PLAYER_SESSION) { it == "metadataFor" } &&
        hasFrame(PLAYER_QUEUE_ENTRY) { it == "load" } &&
        hasFrame(PLAYER_QUEUE_ENTRY) { it == "run" }

private fun Throwable.isReleasedAudioTrack(): Boolean =
    this is IllegalStateException &&
        hasFrame(ANDROID_SINK_OUTPUT) { true } &&
        hasFrame(AUDIO_SINK) { it == "run" }

private inline fun Throwable.hasFrame(className: String, method: (String) -> Boolean): Boolean =
    stackTrace.any { it.className == className && method(it.methodName) }

private const val PLAYER_SESSION = "xyz.gianlu.librespot.player.playback.PlayerSession"
private const val PLAYER_QUEUE = "xyz.gianlu.librespot.player.playback.PlayerQueue"
private const val PLAYER_QUEUE_ENTRY = "xyz.gianlu.librespot.player.playback.PlayerQueueEntry"
private const val STATE_WRAPPER = "xyz.gianlu.librespot.player.StateWrapper"
private const val AUDIO_SINK = "xyz.gianlu.librespot.player.mixing.AudioSink"
private const val ANDROID_SINK_OUTPUT = "xyz.gianlu.librespot.android.sink.AndroidSinkOutput"
