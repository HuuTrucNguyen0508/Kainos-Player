package com.universalmusic.player.platform

import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.ProviderEntityRef
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.Track
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class LibrespotDiscoverOut(
    val ok: Boolean = false,
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val artwork_url: String? = null,
    val tracks: List<LibrespotDiscoverTrack> = emptyList(),
    val error: String? = null,
)

@Serializable
private data class LibrespotDiscoverTrack(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val duration_ms: Int = 0,
    val artwork_url: String? = null,
)

private val discoverJson = Json { ignoreUnknownKeys = true }

actual suspend fun fetchLibrespotDiscoverWeekly(playlistId: String?): Playlist? =
    runCatching { runLibrespotHelper(playlistId?.trim()?.takeIf { it.isNotEmpty() }) }
        .logged("Spotify", "librespot helper failed")
        .getOrNull()
        ?.takeIf { it.ok && !it.id.isNullOrBlank() }
        ?.toPlaylist()

actual suspend fun fetchLibrespotTrackRadio(
    trackId: String,
    excludeCanonicalIds: Set<String>,
    limit: Int?,
): List<Track> {
    require(trackId.isNotBlank() && trackId.all { it.isLetterOrDigit() }) { "bad Spotify track id" }
    val helper = withContext(Dispatchers.IO) { installedHelper }
    check(helper?.support != HelperRadioSupport.MISSING) { staleHelperMessage(helper!!.path) }
    val out = runLibrespotHelper("radio:$trackId", metadataLimitArguments(limit, excludeCanonicalIds))
    check(out.ok && !out.id.isNullOrBlank()) { "librespot radio: ${out.error ?: "no playlist"}" }
    val tracks = out.toPlaylist().tracks.filter { it.canonicalId !in excludeCanonicalIds }
    return if (limit == null) tracks else tracks.take(limit)
}

/**
 * Tells the helper how many tracks to read, and which ones to pass over so they do not use up that
 * number. A helper installed before it took these ignores them and reads the whole playlist.
 */
internal fun metadataLimitArguments(limit: Int?, excludeCanonicalIds: Set<String>): List<String> {
    if (limit == null) return emptyList()
    val skipped = excludeCanonicalIds.filter { it.startsWith("spotify:") }.map { it.removePrefix("spotify:") }
    return listOfNotNull(limit.toString(), skipped.joinToString(",").takeIf { it.isNotEmpty() })
}

/** Runs the librespot helper in [mode] (Discover Weekly when null) and parses its JSON answer. */
private suspend fun runLibrespotHelper(
    mode: String?,
    arguments: List<String> = emptyList(),
): LibrespotDiscoverOut = withContext(Dispatchers.IO) {
    val credentials = LibrespotPaths.defaults().credentialsFile
    check(credentials.exists()) { "no librespot credentials (connect Spotify playback first)" }
    val binary = findDiscoverWeeklyBinary() ?: error("librespot helper kainos-discover-weekly not found")
    val command = buildList {
        add(binary.toAbsolutePath().toString())
        add(credentials.toAbsolutePath().toString())
        mode?.let { add(it) }
        addAll(arguments)
    }
    val stdout = runInterruptible { ProcessBuilder(command).readOutputWithin(90_000) }?.trim()
        ?.takeIf { it.isNotEmpty() } ?: error("librespot helper failed or timed out")
    discoverJson.decodeFromString<LibrespotDiscoverOut>(stdout)
}

private fun LibrespotDiscoverOut.toPlaylist(): Playlist {
    val playlistId = id!!
    val tracks = tracks.mapNotNull { row ->
        if (row.id.isBlank() || row.title.isBlank()) return@mapNotNull null
        Track(
            canonicalId = "spotify:${row.id}",
            title = row.title,
            artists = row.artists
                .filter { it.isNotBlank() }
                .map { ArtistRef("spotify-artist:${it.lowercase()}", it) },
            durationMs = row.duration_ms.takeIf { it > 0 }?.toLong(),
            artwork = row.artwork_url?.let { Artwork(it) },
            sources = listOf(
                PlaybackSource(
                    provider = ProviderId.SPOTIFY,
                    providerTrackId = row.id,
                    quality = com.universalmusic.player.domain.model.spotifyPlaybackQuality,
                    isPlayable = true,
                    handle = PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, row.id, durationMs = row.duration_ms.takeIf { it > 0 }?.toLong()),
                ),
            ),
        )
    }
    return Playlist(
        canonicalId = "spotify-playlist:$playlistId",
        title = name?.takeIf { it.isNotBlank() } ?: "Discover Weekly",
        description = description,
        artwork = artwork_url?.let { Artwork(it) },
        ownerName = "Spotify",
        trackCount = tracks.size,
        tracks = tracks,
        source = ProviderEntityRef(ProviderId.SPOTIFY, playlistId),
    )
}

internal enum class HelperRadioSupport { PRESENT, MISSING, UNKNOWN }

internal class InstalledHelper(val path: Path, val support: HelperRadioSupport)

/** With no arguments the helper prints a usage line naming every mode it has, and exits 2. */
internal fun helperRadioSupport(usage: String?): HelperRadioSupport = when {
    usage.isNullOrBlank() || "Usage:" !in usage -> HelperRadioSupport.UNKNOWN
    "radio:" in usage -> HelperRadioSupport.PRESENT
    else -> HelperRadioSupport.MISSING
}

internal fun staleHelperMessage(path: Path) =
    "The installed Spotify helper $path predates radio mode, so Spotify Search radio cannot work. " +
        "Run scripts/install-librespot.sh to rebuild it."

/** Probed once per process: a helper installed before radio mode silently broke Spotify Search radio. */
private val installedHelper: InstalledHelper? by lazy {
    val binary = findDiscoverWeeklyBinary() ?: return@lazy null
    val usage = runCatching {
        val process = ProcessBuilder(binary.toAbsolutePath().toString()).redirectErrorStream(true).start()
        process.outputStream.close()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            null
        } else {
            process.inputStream.use { it.readNBytes(4_096).toString(Charsets.UTF_8) }
        }
    }.getOrNull()
    InstalledHelper(binary, helperRadioSupport(usage))
}

/** Logs at startup whether Search radio and Discover Weekly can work, without contacting Spotify. */
internal fun logLibrespotHelperStatus() {
    Thread({
        val helper = installedHelper
        val message = when (helper?.support) {
            null -> "kainos-discover-weekly not found; Discover Weekly and Spotify Search radio are off. Run scripts/install-librespot.sh."
            HelperRadioSupport.MISSING -> staleHelperMessage(helper.path)
            HelperRadioSupport.UNKNOWN -> "could not read the usage of ${helper.path}; Spotify Search radio may fail."
            HelperRadioSupport.PRESENT -> "Spotify helper ${helper.path} has radio mode"
        }
        PlaybackTrace.log("Spotify", message)
    }, "kainos-helper-check").apply { isDaemon = true }.start()
}

private fun findDiscoverWeeklyBinary(): Path? {
    val cwd = Path.of("").toAbsolutePath()
    val home = Path.of(System.getProperty("user.home", "."))
    val candidates = buildList {
        System.getenv("KAINOS_DISCOVER_WEEKLY")?.takeIf { it.isNotBlank() }?.let { add(Path.of(it)) }
        // Gradle :desktopApp:run uses desktopApp/ as cwd; repo tools/ lives one level up.
        add(cwd.resolve("tools/librespot-runtime/bin/kainos-discover-weekly"))
        add(cwd.parent.resolve("tools/librespot-runtime/bin/kainos-discover-weekly"))
        add(home.resolve(".local/bin/kainos-discover-weekly"))
        add(home.resolve(".universal-music-player/bin/kainos-discover-weekly"))
        System.getenv("PATH").orEmpty()
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .forEach { add(Path.of(it).resolve("kainos-discover-weekly")) }
    }
    return candidates
        .asSequence()
        .map(Path::normalize)
        .distinct()
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
}
