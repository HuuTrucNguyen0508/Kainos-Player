package com.universalmusic.player.data.cache

import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.platform.JvmYouTubeAudioDownloader
import com.universalmusic.player.platform.YouTubeDownloadResult
import com.universalmusic.player.platform.YouTubeFailureKind
import java.io.ByteArrayOutputStream
import java.io.File
import com.sun.net.httpserver.HttpServer
import com.universalmusic.player.platform.classifyYouTubeFailure
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.*

class HeartedAudioDownloaderTest {
    /** A local server for [body]: `ranges` honours `Range`, otherwise it always sends the whole file. */
    private fun <T> serve(
        body: ByteArray,
        ranges: Boolean = true,
        status: Int? = null,
        claimedTotal: Int = body.size,
        block: (url: URL, requests: List<String?>) -> T,
    ): T {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String?>())
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/audio") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            requests += range
            val match = range?.let { Regex("""bytes=(\d+)-(\d+)""").matchEntire(it) }
            when {
                status != null -> exchange.sendResponseHeaders(status, -1)
                ranges && match != null -> {
                    val first = match.groupValues[1].toInt()
                    if (first >= body.size) {
                        exchange.sendResponseHeaders(416, -1)
                    } else {
                        val last = minOf(match.groupValues[2].toInt(), body.size - 1)
                        exchange.responseHeaders.add("Content-Range", "bytes $first-$last/$claimedTotal")
                        exchange.sendResponseHeaders(206, (last - first + 1).toLong())
                        exchange.responseBody.write(body, first, last - first + 1)
                    }
                }
                else -> {
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.write(body)
                }
            }
            exchange.close()
        }
        server.start()
        try {
            return block(URL("http://127.0.0.1:${server.address.port}/audio"), requests)
        } finally {
            server.stop(0)
        }
    }

    private fun open(url: URL) = { first: Long, last: Long ->
        val connection = (url.openConnection() as HttpURLConnection).apply {
            setRequestProperty("Range", "bytes=$first-$last")
        }
        val status = connection.responseCode
        HeartedAudioPiece(
            status = status,
            contentRange = connection.getHeaderField("Content-Range"),
            contentLength = connection.contentLengthLong.takeIf { it >= 0 },
            body = if (status < 400) connection.inputStream else java.io.ByteArrayInputStream(ByteArray(0)),
            release = connection::disconnect,
        )
    }

    private val audio = ByteArray(25) { it.toByte() }

    @Test fun rangedCopyFetchesEveryPieceInOrder() { serve(audio) { url, requests ->
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Pair<Long, Long?>>()
        assertEquals(25, copyHeartedAudioInRanges(open(url), output, {}, { done, total -> progress += done to total }, chunkBytes = 10))
        assertContentEquals(audio, output.toByteArray())
        assertEquals(listOf("bytes=0-9", "bytes=10-19", "bytes=20-29"), requests.toList())
        assertEquals(25L to 25L, progress.last())
    }
    }

    @Test fun serverIgnoringRangeSendsTheWholeFileOnce() { serve(audio, ranges = false) { url, requests ->
        val output = ByteArrayOutputStream()
        assertEquals(25, copyHeartedAudioInRanges(open(url), output, {}, null, chunkBytes = 10))
        assertContentEquals(audio, output.toByteArray())
        assertEquals(1, requests.size)
    }
    }

    @Test fun refusalCarriesTheStatusAndSortsLikeYtDlp() {
        for ((status, kind) in listOf(
            403 to YouTubeFailureKind.OUTDATED_EXTRACTOR,
            503 to YouTubeFailureKind.TRANSIENT,
            429 to YouTubeFailureKind.TRANSIENT,
        )) serve(audio, status = status) { url, _ ->
            val failure = assertFailsWith<HeartedAudioHttpException> {
                copyHeartedAudioInRanges(open(url), ByteArrayOutputStream(), {}, null, chunkBytes = 10)
            }
            assertEquals(status, failure.status)
            assertEquals(kind, classifyYouTubeFailure(failure.message.orEmpty()))
        }
    }

    @Test fun aFileShorterThanItsTotalFails() { serve(audio, claimedTotal = 30) { url, _ ->
        // Byte 25 of a claimed 30 is past the real end: the server answers 416.
        assertFailsWith<HeartedAudioHttpException> {
            copyHeartedAudioInRanges(open(url), ByteArrayOutputStream(), {}, null, chunkBytes = 10)
        }
    }
    }

    @Test fun rangedCopyPropagatesCancellation() { serve(audio) { url, _ ->
        assertFailsWith<CancellationException> {
            copyHeartedAudioInRanges(open(url), ByteArrayOutputStream(), { throw CancellationException() }, null)
        }
    }
    }

    private fun child(root: File, succeeds: Boolean = false, ending: String? = null): File {
        val script = File(root, "fake-yt-dlp")
        // yt-dlp's fourth argument is the output template and its seventh the --print-to-file
        // target. A sleeping shell keeps stdout open.
        script.writeText("""
            #!/bin/sh
            echo ${'$'}${'$'} > '${root.path}/pid'
            template="${'$'}4"
            meta="${'$'}7"
            output="${'$'}{template%.*}.m4a"
            printf audio > "${'$'}output.part"
            echo '[download] 10%'
            ${ending ?: if (succeeds) "mv \"\$output.part\" \"\$output\"\nexit 0" else "sleep 30"}
        """.trimIndent())
        assertTrue(script.setExecutable(true))
        return script
    }

    private fun assertChildStopped(root: File) {
        val pid = File(root, "pid").readText().trim().toLong()
        assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false))
        assertEquals(emptyList(), File(root, "audio").listFiles().orEmpty().map { it.name })
    }

    @Test fun processDeadlineIncludesChildHoldingStdoutOpenAndCleansPartial() = runBlocking {
        val root = createTempDirectory("downloader-timeout").toFile()
        try {
            val script = child(root)
            val start = System.nanoTime()
            val result = withTimeout(5_000) {
                JvmYouTubeAudioDownloader({ script.toPath() }, timeoutMillis = 200)
                    .downloadAudio("video", File(root, "audio").path, "attempt", null)
            }
            val failed = assertIs<YouTubeDownloadResult.Failed>(result)
            assertEquals(YouTubeFailureKind.TRANSIENT, failed.kind)
            assertTrue(failed.reason.startsWith("yt-dlp did not finish"), failed.reason)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 4_000)
            assertChildStopped(root)
        } finally { root.deleteRecursively() }
    }

    @Test fun cancellationKillsChildAndCleansPartial() = runBlocking {
        val root = createTempDirectory("downloader-cancel").toFile()
        try {
            val script = child(root)
            val task = async {
                JvmYouTubeAudioDownloader({ script.toPath() })
                    .downloadAudio("video", File(root, "audio").path, "attempt", null)
            }
            withTimeout(5_000) { while (!File(root, "pid").exists()) delay(10) }
            task.cancelAndJoin()
            assertChildStopped(root)
        } finally { root.deleteRecursively() }
    }

    @Test fun successfulChildPublishesAudioAndPreservesExistingFiles() = runBlocking {
        val root = createTempDirectory("downloader-success").toFile()
        try {
            val script = child(root, succeeds = true)
            val directory = File(root, "audio").apply { mkdirs() }
            val existing = File(directory, "existing.m4a").apply { writeText("keep") }
            val downloader = JvmYouTubeAudioDownloader({ script.toPath() }, timeoutMillis = 1_000)
            assertIs<YouTubeDownloadResult.Failed>(downloader.downloadAudio("video", directory.path, "existing", null))
            assertEquals("keep", existing.readText())
            val result = downloader.downloadAudio("video", directory.path, "attempt", null)
            val audio = assertIs<YouTubeDownloadResult.Downloaded>(result).audio
            assertEquals("audio", File(audio.absolutePath).readText())
            // No format line from yt-dlp: the container hints at the codec, and the tier is not inflated.
            assertEquals("aac", audio.quality?.codec)
            assertEquals(QualityTier.STANDARD, audio.quality?.tier)
            assertNull(audio.quality?.bitrateKbps)
            assertFalse(File(directory, "attempt.m4a.part").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun failureKeepsYtDlpErrorAsTheReason() = runBlocking {
        val root = createTempDirectory("downloader-error").toFile()
        try {
            val script = child(root, ending = "echo 'WARNING: [youtube] minor'\n" +
                "echo 'ERROR: [youtube] video: Video unavailable. This video is private' >&2\nexit 1")
            val result = JvmYouTubeAudioDownloader({ script.toPath() }, timeoutMillis = 2_000)
                .downloadAudio("video", File(root, "audio").path, "attempt", null)
            val failed = assertIs<YouTubeDownloadResult.Failed>(result)
            assertEquals(YouTubeFailureKind.PERMANENT, failed.kind)
            assertEquals("ERROR: [youtube] video: Video unavailable. This video is private", failed.reason)
            assertChildStopped(root)
        } finally { root.deleteRecursively() }
    }

    @Test fun botCheckReportsAnOutdatedExtractor() = runBlocking {
        val root = createTempDirectory("downloader-bot").toFile()
        try {
            val script = child(root, ending = "echo \"ERROR: [youtube] video: Sign in to confirm you're not a bot\" >&2\nexit 1")
            val result = JvmYouTubeAudioDownloader({ script.toPath() }, timeoutMillis = 2_000)
                .downloadAudio("video", File(root, "audio").path, "attempt", null)
            assertEquals(YouTubeFailureKind.OUTDATED_EXTRACTOR, assertIs<YouTubeDownloadResult.Failed>(result).kind)
        } finally { root.deleteRecursively() }
    }

    @Test fun downloadedFileIsLabelledWithTheFormatYtDlpFetched() = runBlocking {
        val root = createTempDirectory("downloader-quality").toFile()
        try {
            val script = child(root, ending = "printf 'opus\\t129.476\\t48000\\n' > \"\$meta\"\n" +
                "mv \"\$output.part\" \"\$output\"\nexit 0")
            val result = JvmYouTubeAudioDownloader({ script.toPath() }, timeoutMillis = 2_000)
                .downloadAudio("video", File(root, "audio").path, "attempt", null)
            val quality = assertIs<YouTubeDownloadResult.Downloaded>(result).audio.quality
            assertEquals("opus", quality?.codec)
            assertEquals(129, quality?.bitrateKbps)
            assertEquals(48_000, quality?.sampleRateHz)
            assertEquals(QualityTier.STANDARD, quality?.tier)
        } finally { root.deleteRecursively() }
    }
}
