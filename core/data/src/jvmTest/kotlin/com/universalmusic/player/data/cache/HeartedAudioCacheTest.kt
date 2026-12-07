package com.universalmusic.player.data.cache

import com.universalmusic.player.platform.YouTubeDownloadResult
import com.universalmusic.player.platform.YouTubeFailureKind
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.DownloadedYouTubeAudio
import com.universalmusic.player.platform.YouTubeAudioDownloader
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class HeartedAudioCacheTest {
    @Test
    fun storesAndHydratesLocalSourceWithoutStreamUrls() {
        val root = createTempDirectory("kainos-hearted-audio")
        try {
            val disk = FileHeartedAudioCacheDisk(root)
            val cache = DefaultHeartedAudioCache(disk)
            val audio = root.resolve("audio")
            Files.createDirectories(audio)
            val file = audio.resolve("track.m4a")
            Files.write(file, ByteArray(64) { 7 })
            val uri = file.toUri().toASCIIString()
            runBlocking {
                cache.put(
                    HeartedAudioCacheEntry(
                        ownerCanonicalId = "yt:abc",
                        youtubeVideoId = "abc",
                        localUri = uri,
                        qualityTier = QualityTier.HIGH.name,
                        sizeBytes = 64,
                        downloadedAtMs = 1,
                    ),
                )
                val entry = cache.get("yt:abc")
                assertNotNull(entry)
                val track = Track(
                    canonicalId = "yt:abc",
                    title = "Song",
                    artists = listOf(ArtistRef("a", "Artist")),
                    sources = listOf(
                        PlaybackSource(
                            provider = ProviderId.YOUTUBE_MUSIC,
                            providerTrackId = "abc",
                            isPlayable = true,
                            handle = PlaybackHandle.ProviderPlayback(ProviderId.YOUTUBE_MUSIC, "abc"),
                        ),
                    ),
                ).withHeartedAudioCache(entry)
                assertTrue(track.sources.any { it.provider == ProviderId.LOCAL && it.handle is PlaybackHandle.Url })
                assertNull(track.sources.first { it.provider == ProviderId.YOUTUBE_MUSIC }.streamUrl)
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun serviceCachesYoutubeHeartsBeforeSpotify() {
        runBlocking {
            val root = createTempDirectory("kainos-hearted-queue")
            try {
                val disk = FileHeartedAudioCacheDisk(root)
                val cache = DefaultHeartedAudioCache(disk)
                val order = mutableListOf<String>()
                val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                val downloader = object : YouTubeAudioDownloader {
                    override fun isAvailable(): Boolean = true
                    override suspend fun downloadAudio(
                        videoId: String,
                        destinationDirectory: String,
                        fileBaseName: String,
                        onProgress: ((Long, Long?) -> Unit)?,
                    ): YouTubeDownloadResult {
                        gate.await()
                        order += videoId
                        val dir = root.resolve("audio")
                        Files.createDirectories(dir)
                        val file = dir.resolve("$fileBaseName.m4a")
                        Files.write(file, byteArrayOf(1, 2, 3))
                        return YouTubeDownloadResult.Downloaded(DownloadedYouTubeAudio(
                            absolutePath = file.toAbsolutePath().toString(),
                            quality = AudioQuality(tier = QualityTier.HIGH, codec = "m4a"),
                            sizeBytes = 3,
                        ))
                    }
                }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val service = HeartedAudioCacheService(
                    scope = scope,
                    cache = cache,
                    downloader = downloader,
                    youtubeSearch = {
                        listOf(
                            Track(
                                canonicalId = "yt:mirror",
                                title = "Song",
                                artists = listOf(ArtistRef("a", "Artist")),
                                sources = listOf(
                                    PlaybackSource(
                                        provider = ProviderId.YOUTUBE_MUSIC,
                                        providerTrackId = "mirror",
                                        isPlayable = true,
                                        handle = PlaybackHandle.ProviderPlayback(ProviderId.YOUTUBE_MUSIC, "mirror"),
                                    ),
                                ),
                            ),
                        )
                    },
                )
                val spotify = Track(
                    canonicalId = "spotify:1",
                    title = "Song",
                    artists = listOf(ArtistRef("a", "Artist")),
                    sources = listOf(
                        PlaybackSource(
                            provider = ProviderId.SPOTIFY,
                            providerTrackId = "1",
                            isPlayable = true,
                            handle = PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, "1"),
                        ),
                    ),
                )
                val youtube = Track(
                    canonicalId = "yt:direct",
                    title = "Other",
                    artists = listOf(ArtistRef("a", "Artist")),
                    sources = listOf(
                        PlaybackSource(
                            provider = ProviderId.YOUTUBE_MUSIC,
                            providerTrackId = "direct",
                            isPlayable = true,
                            handle = PlaybackHandle.ProviderPlayback(ProviderId.YOUTUBE_MUSIC, "direct"),
                        ),
                    ),
                )
                service.enqueue(spotify)
                service.enqueue(youtube)
                delay(50)
                gate.complete(Unit)
                val deadline = System.currentTimeMillis() + 5_000
                while (order.size < 2 && System.currentTimeMillis() < deadline) {
                    delay(50)
                }
                assertEquals(listOf("direct", "mirror"), order)
                assertNotNull(cache.get("yt:direct"))
                assertNotNull(cache.get("spotify:1"))
            } finally {
                root.toFile().deleteRecursively()
            }
        }
    }

    @Test
    fun budgetEvictionSkipsPinnedAndRecordsHistory() {
        val root = createTempDirectory("kainos-hearted-evict")
        try {
            val disk = FileHeartedAudioCacheDisk(root)
            val cache = DefaultHeartedAudioCache(disk, maxBytes = 120)
            val audio = root.resolve("audio")
            Files.createDirectories(audio)
            fun writeEntry(id: String, size: Int, at: Long): HeartedAudioCacheEntry {
                val file = audio.resolve("$id.m4a")
                Files.write(file, ByteArray(size) { 1 })
                return HeartedAudioCacheEntry(
                    ownerCanonicalId = id,
                    youtubeVideoId = id,
                    localUri = file.toUri().toASCIIString(),
                    sizeBytes = size.toLong(),
                    downloadedAtMs = at,
                )
            }
            runBlocking {
                cache.put(writeEntry("old", 50, 1))
                cache.put(writeEntry("pinned", 50, 2))
                cache.setPinned("pinned", true)
                cache.put(
                    writeEntry("incoming", 50, 3),
                    eviction = EvictionRequest(protectedOwners = setOf("pinned")),
                )
                assertNull(cache.get("old"))
                assertNotNull(cache.get("pinned"))
                assertNotNull(cache.get("incoming"))
                val evictions = cache.recentEvictions()
                assertTrue(evictions.any { it.ownerCanonicalId == "old" && it.reason == "storage budget" })
                assertTrue(evictions.none { it.ownerCanonicalId == "pinned" })
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun matchOverridePersistsAndSurvivesRestartIndex() {
        val root = createTempDirectory("kainos-hearted-override")
        try {
            val disk = FileHeartedAudioCacheDisk(root)
            val cache = DefaultHeartedAudioCache(disk)
            runBlocking {
                cache.setMatchOverride("spotify:1", "better-video")
                assertEquals("better-video", cache.matchOverride("spotify:1"))
            }
            val reloaded = DefaultHeartedAudioCache(FileHeartedAudioCacheDisk(root))
            runBlocking {
                assertEquals("better-video", reloaded.matchOverride("spotify:1"))
                reloaded.clearMatchOverride("spotify:1")
                assertNull(reloaded.matchOverride("spotify:1"))
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun playingOwnerIsNotEvictedForBudget() {
        val root = createTempDirectory("kainos-hearted-playing")
        try {
            val disk = FileHeartedAudioCacheDisk(root)
            val cache = DefaultHeartedAudioCache(disk, maxBytes = 100)
            val audio = root.resolve("audio")
            Files.createDirectories(audio)
            fun writeEntry(id: String, size: Int, at: Long): HeartedAudioCacheEntry {
                val file = audio.resolve("$id.m4a")
                Files.write(file, ByteArray(size) { 2 })
                return HeartedAudioCacheEntry(
                    ownerCanonicalId = id,
                    youtubeVideoId = id,
                    localUri = file.toUri().toASCIIString(),
                    sizeBytes = size.toLong(),
                    downloadedAtMs = at,
                )
            }
            runBlocking {
                cache.put(writeEntry("playing", 60, 1))
                cache.put(writeEntry("other", 30, 2))
                runCatching {
                    cache.put(
                        writeEntry("new", 60, 3),
                        eviction = EvictionRequest(protectedOwners = setOf("playing")),
                    )
                }
                assertNotNull(cache.get("playing"))
                // "other" may be evicted; playing must remain.
                assertTrue(cache.recentEvictions().none { it.ownerCanonicalId == "playing" })
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun noMatchFailuresFromTheOldMatcherAreSearchedAgainOnce() {
        val root = createTempDirectory("kainos-hearted-legacy-no-match")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = DefaultHeartedAudioCache(FileHeartedAudioCacheDisk(root))
            val searches = mutableListOf<String>()
            val service = HeartedAudioCacheService(scope, cache, NeverDownloads, youtubeSearch = { query ->
                synchronized(searches) { searches += query }
                emptyList()
            })
            fun spotify(id: String, title: String) = Track(
                canonicalId = "spotify:$id",
                title = title,
                artists = listOf(ArtistRef("a", "Artist")),
                sources = listOf(PlaybackSource(ProviderId.SPOTIFY, id, isPlayable = true,
                    handle = PlaybackHandle.ProviderPlayback(ProviderId.SPOTIFY, id))),
            )
            runBlocking {
                cache.recordFailure(HeartedCacheFailure("spotify:old", "No suitable YouTube match found.", 1, null, "PERMANENT"))
                service.enqueueMissing(listOf(spotify("old", "Old")))
                val deadline = System.currentTimeMillis() + 5_000
                while (cache.failure("spotify:old")?.message == "No suitable YouTube match found." && System.currentTimeMillis() < deadline) delay(20)
                while (synchronized(searches) { searches.isEmpty() } && System.currentTimeMillis() < deadline) delay(20)
                assertEquals(listOf("Old Artist"), synchronized(searches) { searches.toList() })
                while (cache.failure("spotify:old") == null && System.currentTimeMillis() < deadline) delay(20)
                // The new failure carries the new text, so the next launch does not search again.
                service.enqueueMissing(listOf(spotify("old", "Old")))
                delay(200)
                assertEquals(1, synchronized(searches) { searches.size })
            }
        } finally {
            scope.cancel()
            root.toFile().deleteRecursively()
        }
    }
}

/** Available, but no test using it reaches a download: the search finds nothing. */
private object NeverDownloads : YouTubeAudioDownloader {
    override fun isAvailable(): Boolean = true
    override suspend fun downloadAudio(
        videoId: String,
        destinationDirectory: String,
        fileBaseName: String,
        onProgress: ((bytesCopied: Long, totalBytes: Long?) -> Unit)?,
    ): YouTubeDownloadResult = error("unexpected download of $videoId")
}
