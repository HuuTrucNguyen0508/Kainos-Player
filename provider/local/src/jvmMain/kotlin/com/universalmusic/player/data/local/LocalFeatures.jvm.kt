package com.universalmusic.player.data.local

import com.universalmusic.player.data.feature.isrcOrNull
import com.universalmusic.player.data.loudness.LoudnessSubject
import com.universalmusic.player.data.loudness.loudnessLocationKey
import com.universalmusic.player.platform.readOutputWithin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

actual fun createLocalFeatureAnalyzer(): LocalFeatureAnalyzer? =
    onPath("ffmpeg")?.let { ffmpeg -> FfmpegFeatureAnalyzer(ffmpeg, onPath("ffprobe"), onPath("nice"), onPath("ionice")) }

/**
 * Reads the ISRC tag with ffprobe, then decodes the whole file once to mono 22,050 Hz with ffmpeg at
 * the lowest CPU and I/O priority on one thread. Samples are measured as they arrive and never
 * kept. A file over [MAX_DURATION_MS] is a mix or a recording, not a song, and is not decoded.
 */
internal class FfmpegFeatureAnalyzer(
    private val ffmpeg: String,
    private val ffprobe: String?,
    private val nice: String?,
    private val ionice: String? = null,
) : LocalFeatureAnalyzer {
    override suspend fun analyse(subject: LoudnessSubject): LocalFeatureAnalysis? {
        val path = loudnessLocationKey(subject.location)
        if (!File(path).isFile) return null
        val probe = probe(path)
        if ((probe.durationMs ?: subject.durationMs ?: 0) > MAX_DURATION_MS) return LocalFeatureAnalysis(null, probe.isrc)
        val extractor = TrackFeatureExtractor(SAMPLE_RATE)
        val exit = decodePcm(command(path)) { samples, count -> extractor.add(samples, count) }
        if (exit in KILLED) return null
        val readable = exit == 0 && extractor.samples <= MAX_DURATION_MS / 1_000 * SAMPLE_RATE
        return LocalFeatureAnalysis(if (readable) extractor.features() else null, probe.isrc)
    }

    private suspend fun probe(path: String): FeatureProbe {
        if (ffprobe == null) return FeatureProbe()
        val command = lowPriority() + listOf(ffprobe, "-v", "error", "-select_streams", "a:0", "-show_entries",
            "format=duration:format_tags=$ISRC_TAGS:stream_tags=$ISRC_TAGS", "-of", "json", path)
        return runInterruptible(Dispatchers.IO) { ProcessBuilder(command).readOutputWithin(PROBE_TIMEOUT_MS) }
            ?.let(::parseFeatureProbe) ?: FeatureProbe()
    }

    /** The cap one second over the limit still ends a file whose length no one could tell beforehand. */
    internal fun command(path: String): List<String> = lowPriority() + listOf(
        ffmpeg, "-nostdin", "-hide_banner", "-v", "error", "-threads", "1",
        "-t", (MAX_DURATION_MS / 1_000 + 1).toString(), "-i", path, "-map", "0:a:0", "-filter_threads", "1",
        "-af", "aresample=$SAMPLE_RATE,aformat=sample_fmts=flt:channel_layouts=mono", "-f", "f32le", "-",
    )

    private fun lowPriority(): List<String> = buildList {
        if (ionice != null) addAll(listOf(ionice, "-c", "3"))
        if (nice != null) addAll(listOf(nice, "-n", "19"))
    }

    companion object {
        const val SAMPLE_RATE = 22_050
        const val MAX_DURATION_MS = 3 * 60 * 60_000L
        private const val PROBE_TIMEOUT_MS = 30_000L
        private const val ISRC_TAGS = "isrc,tsrc"

        /** ffmpeg's own code for a caught signal, then SIGINT, SIGKILL and SIGTERM as Java reports them. */
        private val KILLED = setOf(255, 130, 137, 143)
    }
}

internal data class FeatureProbe(val durationMs: Long? = null, val isrc: String? = null)

private val featureProbeJson = Json { ignoreUnknownKeys = true }

/**
 * Tag keys keep the container's spelling (`ISRC` in FLAC, `TSRC` in ID3) and may sit on the stream
 * instead of the format. A file that names several codes gives its first valid one.
 */
internal fun parseFeatureProbe(rawJson: String): FeatureProbe {
    val root = runCatching { featureProbeJson.decodeFromString(FeatureProbeRoot.serializer(), rawJson) }.getOrNull()
        ?: return FeatureProbe()
    val tags = (listOf(root.format?.tags) + root.streams.map { it.tags }).filterNotNull()
        .map { source -> source.entries.associate { (key, value) -> key.lowercase() to value } }
    val isrc = tags.firstNotNullOfOrNull { source ->
        listOf("isrc", "tsrc").firstNotNullOfOrNull { key ->
            source[key]?.let { raw -> isrcOrNull(raw) ?: raw.split(';', ',', '/').firstNotNullOfOrNull(::isrcOrNull) }
        }
    }
    return FeatureProbe(root.format?.duration?.toDoubleOrNull()?.times(1_000)?.toLong()?.takeIf { it > 0 }, isrc)
}

@Serializable
private data class FeatureProbeRoot(val streams: List<FeatureProbeTags> = emptyList(), val format: FeatureProbeTags? = null)

@Serializable
private data class FeatureProbeTags(val duration: String? = null, val tags: Map<String, String>? = null)
