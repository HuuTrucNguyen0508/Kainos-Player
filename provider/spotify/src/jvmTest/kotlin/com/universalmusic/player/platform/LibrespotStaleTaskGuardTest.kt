package com.universalmusic.player.platform

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.RejectedExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LibrespotStaleTaskGuardTest {
    /** The frames from the phone trace of 2026-11-04 14:37:44, which killed the app at each track end. */
    private fun endOfContextFailure() = IllegalStateException("Cannot set output for PlayerQueueEntry{0192c31b381f3cb9f80d563a60807f31}").apply {
        stackTrace = arrayOf(
            frame(QUEUE_ENTRY, "setOutput", 227),
            frame(SESSION, "playInternal", 282),
            frame(SESSION, "advance", 131),
            frame(SESSION, "playbackEnded", 157),
            frame(QUEUE_ENTRY, "run", 363),
        )
    }

    /** The frames from the phone trace of 2026-11-04 21:37:13, after skipping a track that was still loading. */
    private fun closedSessionLoadRetry(poolState: String = "Terminated") = RejectedExecutionException(
        "Task PlayerQueueEntry{01e453c7bc7f6e76140e8800eff14850} rejected from java.util.concurrent.ThreadPoolExecutor@5bc3d42" +
            "[$poolState, pool size = 0, active threads = 0, queued tasks = 0, completed tasks = 1]",
    ).apply {
        stackTrace = arrayOf(
            StackTraceElement("java.util.concurrent.ThreadPoolExecutor\$AbortPolicy", "rejectedExecution", "ThreadPoolExecutor.java", 2050),
            StackTraceElement("java.util.concurrent.ThreadPoolExecutor", "execute", "ThreadPoolExecutor.java", 1338),
            StackTraceElement("xyz.gianlu.librespot.player.playback.PlayerQueue", "swap", "PlayerQueue.java", 106),
            frame(SESSION, "lambda\$loadingError\$2", 174),
            StackTraceElement("java.util.concurrent.ThreadPoolExecutor", "runWorker", "ThreadPoolExecutor.java", 1100),
        )
    }

    /** The frames from the phone trace of 2026-11-09 10:45:01, after a PANIC released the AudioTrack. */
    private fun releasedAudioTrack() = IllegalStateException("Unable to retrieve AudioTrack pointer for stop()").apply {
        stackTrace = arrayOf(
            StackTraceElement("android.media.AudioTrack", "native_stop", "AudioTrack.java", -2),
            StackTraceElement("android.media.AudioTrack", "stop", "AudioTrack.java", 3088),
            StackTraceElement("xyz.gianlu.librespot.android.sink.AndroidSinkOutput", "stop", "AndroidSinkOutput.java", 99),
            StackTraceElement("xyz.gianlu.librespot.player.mixing.AudioSink", "run", "AudioSink.java", 160),
            StackTraceElement("java.lang.Thread", "run", "Thread.java", 1571),
        )
    }

    private fun closedStreamRead() = NullPointerException("Attempt to get length of null array").apply {
        stackTrace = arrayOf(
            frame("xyz.gianlu.librespot.audio.AbsChunkedInputStream", "read", 216),
            frame("xyz.gianlu.librespot.audio.decoders.VorbisDecoder", "readInternal", 180),
            frame("xyz.gianlu.librespot.player.decoders.Decoder", "writeSomeTo", 48),
            frame(QUEUE_ENTRY, "run", 341),
        )
    }

    private fun staleCrossfadeMetadataLoad() = IndexOutOfBoundsException("Index 0 out of bounds for length 0").apply {
        stackTrace = arrayOf(
            frame("java.util.ArrayList", "get", 435),
            frame("xyz.gianlu.librespot.player.StateWrapper", "getCurrentTrack", 849),
            frame("xyz.gianlu.librespot.player.StateWrapper", "metadataFor", 661),
            frame("xyz.gianlu.librespot.player.Player\$3", "metadataFor", 484),
            frame(SESSION, "metadataFor", 200),
            frame(QUEUE_ENTRY, "load", 132),
            frame(QUEUE_ENTRY, "run", 289),
        )
    }

    private fun unauthenticatedSession() = IllegalStateException("Session isn't authenticated!").apply {
        stackTrace = arrayOf(
            frame("xyz.gianlu.librespot.core.Session", "audioKey", 592),
            frame("xyz.gianlu.librespot.audio.cdn.CdnFeedHelper", "loadTrack", 60),
            frame("xyz.gianlu.librespot.audio.cdn.CdnFeedHelper", "loadTrack", 72),
            frame("xyz.gianlu.librespot.audio.PlayableContentFeeder", "loadStream", 139),
            frame("xyz.gianlu.librespot.audio.PlayableContentFeeder", "loadTrack", 166),
            frame("xyz.gianlu.librespot.audio.PlayableContentFeeder", "loadTrack", 116),
            frame("xyz.gianlu.librespot.audio.PlayableContentFeeder", "load", 86),
            frame(QUEUE_ENTRY, "load", 115),
            frame(QUEUE_ENTRY, "run", 289),
        )
    }

    @Test fun closedStreamReadIsIgnoredWithoutRebuilding() {
        assertHandling("player-queue-96652738", closedStreamRead(), forward = false, rebuilds = 0)
    }

    @Test fun staleCrossfadeMetadataLoadIsIgnoredWithoutRebuilding() {
        assertHandling("player-queue-96652738", staleCrossfadeMetadataLoad(), forward = false, rebuilds = 0)
    }

    @Test fun staleMetadataEnrichmentAtTrackEndIsIgnoredWithoutRebuilding() {
        val failure = UnsupportedOperationException().apply {
            stackTrace = arrayOf(
                frame("com.google.protobuf.MapField", "ensureMutable", 256),
                frame("com.google.protobuf.MapField\$MutabilityAwareMap", "put", 297),
                frame("com.spotify.connectstate.Player\$ProvidedTrack\$Builder", "putMetadata", 6454),
                frame("xyz.gianlu.librespot.player.StateWrapper", "enrichWithMetadata", 399),
                frame("xyz.gianlu.librespot.player.StateWrapper", "enrichWithMetadata", 383),
                frame("xyz.gianlu.librespot.player.Player\$3", "trackChanged", 415),
                frame(SESSION, "advance", 132),
                frame(SESSION, "playbackEnded", 157),
                frame(QUEUE_ENTRY, "run", 363),
            )
        }
        assertHandling("player-queue-233696287", failure, forward = false, rebuilds = 0)
    }

    @Test fun unknownAudioSinkFailureRequestsOneRebuild() {
        val failure = IllegalStateException("audio worker failed").apply {
            stackTrace = arrayOf(frame("xyz.gianlu.librespot.player.mixing.AudioSink", "run", 160))
        }
        assertHandling("player-audio-sink", failure, forward = false, rebuilds = 1)
    }

    @Test fun virtualMachineErrorsReachThePreviousHandler() {
        for (failure in listOf(OutOfMemoryError("test failure"), StackOverflowError("test failure"))) {
            failure.stackTrace = unauthenticatedSession().stackTrace
            assertHandling("player-queue-96652738", failure, forward = true, rebuilds = 0)
        }
    }

    @Test fun crashLoggingAndGuardStayInstalledOnceInEitherOrder() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val originalOut = System.out
        try {
            for (guardFirst in listOf(false, true)) {
                val forwarded = mutableListOf<String>()
                val output = ByteArrayOutputStream()
                System.setOut(PrintStream(output))
                Thread.setDefaultUncaughtExceptionHandler { thread, _ -> forwarded += thread.name }
                if (guardFirst) {
                    installLibrespotStaleTaskGuard { error("The original callback should have been replaced") }
                    installCrashLogging()
                } else {
                    installCrashLogging()
                    installLibrespotStaleTaskGuard { error("The original callback should have been replaced") }
                }
                val installed = Thread.getDefaultUncaughtExceptionHandler()
                var rebuilds = 0
                repeat(3) {
                    installCrashLogging()
                    installLibrespotStaleTaskGuard { rebuilds++ }
                }

                Thread({ throw unauthenticatedSession() }, "player-queue-96652738").apply { start(); join() }
                Thread({ error("unrelated error") }, "other-worker").apply { start(); join() }

                val log = output.toString()
                assertTrue(log.contains("[Librespot] player-queue-96652738 died"), log)
                assertEquals(listOf("other-worker"), forwarded)
                assertEquals(listOf("[Crash] uncaught on other-worker"), Regex("\\[Crash] uncaught on .*").findAll(log).map { it.value }.toList(), log)
                assertEquals(1, rebuilds)
                assertSame(installed, Thread.getDefaultUncaughtExceptionHandler())
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
            System.setOut(originalOut)
        }
    }

    @Test fun unauthenticatedWorkerRequestsOneRebuild() {
        assertHandling("player-queue-96652738", unauthenticatedSession(), forward = false, rebuilds = 1)
    }

    @Test fun librespotFrameInCauseAlsoRequestsARebuild() {
        val wrappedFailure = RuntimeException("Worker failed", unauthenticatedSession())
        assertHandling("player-session-45586647", wrappedFailure, forward = false, rebuilds = 1)
    }

    @Test fun otherFailuresReachThePreviousHandler() {
        assertHandling("player-queue-96652738", IllegalStateException("elsewhere"), forward = true, rebuilds = 0)
        assertHandling("main", unauthenticatedSession(), forward = true, rebuilds = 0)
        assertHandling("main", closedStreamRead(), forward = true, rebuilds = 0)
    }

    private fun assertHandling(threadName: String, failure: Throwable, forward: Boolean, rebuilds: Int) {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val forwarded = mutableListOf<Pair<Thread, Throwable>>()
        var rebuildCount = 0
        try {
            Thread.setDefaultUncaughtExceptionHandler { thread, error -> forwarded += thread to error }
            installLibrespotStaleTaskGuard { rebuildCount++ }

            val worker = Thread({ throw failure }, threadName)
            worker.start()
            worker.join()

            assertEquals(if (forward) listOf(worker to failure) else emptyList(), forwarded)
            assertEquals(rebuilds, rebuildCount)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test fun staleLibrespotTasksNoLongerKillTheAppButOtherCrashesStillDo() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val forwarded = mutableListOf<Throwable>()
        var rebuilds = 0
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, error -> forwarded += error }
            installLibrespotStaleTaskGuard()
            installLibrespotStaleTaskGuard(onPlayerWorkerDied = { rebuilds++ })
            for ((name, failure) in listOf(
                "player-queue-146042085" to endOfContextFailure(),
                "player-session-45586647" to closedSessionLoadRetry(),
                "player-audio-sink" to releasedAudioTrack(),
            )) {
                val thread = Thread({ throw failure }, name)
                thread.start()
                thread.join()
            }
            assertEquals(emptyList(), forwarded)
            assertEquals(1, rebuilds)

            val handler = Thread.getDefaultUncaughtExceptionHandler()
            val thread = Thread.currentThread()
            handler.uncaughtException(thread, IllegalStateException("Cannot set output for PlayerQueueEntry{x}"))
            handler.uncaughtException(thread, closedSessionLoadRetry(poolState = "Running"))
            handler.uncaughtException(thread, RejectedExecutionException("Task PlayerQueueEntry{y} rejected"))
            handler.uncaughtException(thread, IllegalStateException("Unable to retrieve AudioTrack pointer for stop()"))
            handler.uncaughtException(thread, RuntimeException("elsewhere"))
            assertEquals(
                listOf("IllegalStateException", "RejectedExecutionException", "RejectedExecutionException", "IllegalStateException", "RuntimeException"),
                forwarded.map { it::class.simpleName },
            )
            assertEquals(1, rebuilds)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    private fun frame(className: String, method: String, line: Int) =
        StackTraceElement(className, method, className.substringAfterLast('.') + ".java", line)

    private companion object {
        const val SESSION = "xyz.gianlu.librespot.player.playback.PlayerSession"
        const val QUEUE_ENTRY = "xyz.gianlu.librespot.player.playback.PlayerQueueEntry"
    }
}
