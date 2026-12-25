package com.universalmusic.player.data.local

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs an ffmpeg [command] that writes f32le PCM to its standard output, hands the samples to
 * [onSamples] as they arrive and returns the exit code. Cancelling, an exception and the end of
 * this JVM all kill the child.
 */
internal suspend fun decodePcm(command: List<String>, onSamples: (FloatArray, Int) -> Unit): Int {
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val shutdown = Thread({ process.destroyForcibly() }, "kainos-decode-stop")
    return try {
        Runtime.getRuntime().addShutdownHook(shutdown)
        process.outputStream.close()
        coroutineScope {
            // A blocked pipe read ignores interrupts; killing ffmpeg is what ends it on cancel.
            val killer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { process.destroyForcibly() } }
            async(Dispatchers.IO) {
                readSamples(process, onSamples)
                process.waitFor()
            }.await().also { killer.cancel() }
        }
    } finally {
        if (process.isAlive) process.destroyForcibly()
        try { Runtime.getRuntime().removeShutdownHook(shutdown) } catch (_: IllegalStateException) {
            // JVM shutdown is already running this hook.
        }
    }
}

private suspend fun readSamples(process: Process, onSamples: (FloatArray, Int) -> Unit) {
    val bytes = ByteArray(64 * 1024)
    val floats = FloatArray(bytes.size / 4)
    var carry = 0
    process.inputStream.use { input ->
        while (true) {
            val read = input.read(bytes, carry, bytes.size - carry)
            if (read < 0) break
            val available = carry + read
            val whole = available / 4
            ByteBuffer.wrap(bytes, 0, whole * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats, 0, whole)
            onSamples(floats, whole)
            carry = available - whole * 4
            bytes.copyInto(bytes, 0, whole * 4, available)
            currentCoroutineContext().ensureActive()
        }
    }
}
