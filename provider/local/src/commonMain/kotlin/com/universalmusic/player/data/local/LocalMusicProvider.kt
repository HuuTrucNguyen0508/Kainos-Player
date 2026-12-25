package com.universalmusic.player.data.local

import com.universalmusic.player.data.history.HOME_SHELF_LIMIT
import com.universalmusic.player.platform.logged
import com.universalmusic.player.data.sync.localKeyHeartContentKey
import com.universalmusic.player.domain.model.Album
import com.universalmusic.player.domain.model.AlbumRef
import com.universalmusic.player.domain.model.Artist
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.Playlist
import com.universalmusic.player.domain.model.ProviderCapabilities
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.SearchResult
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.provider.MusicProvider
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LocalMusicProvider(
    private val source: LocalTrackSource,
    private val cache: LocalLibraryScanCache? = null,
    private val configKey: () -> String = { "" },
    private val embeddedArtwork: LocalEmbeddedArtworkExtractor? = null,
    private val contentKeyReader: LocalContentKeyReader? = null,
    private val tagReader: LocalTagReader? = null,
    private val onAlbumsRekeyed: (Map<String, List<AlbumRef>>) -> Unit = {},
) : MusicProvider {
    override val providerId: ProviderId = ProviderId.LOCAL

    private val mutableState = MutableStateFlow(ProviderState.AVAILABLE)
    override val state: StateFlow<ProviderState> = mutableState.asStateFlow()

    private val mutableScanResult = MutableStateFlow<LocalScanResult?>(null)
    val scanResult: StateFlow<LocalScanResult?> = mutableScanResult.asStateFlow()

    /** Latest platform snapshot; embedded artwork is filled in here and persisted back to [cache]. */
    private val scanned = MutableStateFlow<List<LocalTrack>>(emptyList())
    var lastScanStats: LocalScanStats? = null
        private set
    private val mutableLibraryTracks = MutableStateFlow<List<Track>>(emptyList())
    val libraryTracks: StateFlow<List<Track>> = mutableLibraryTracks.asStateFlow()
    private val mutableAlbumAliases = MutableStateFlow<Map<String, List<AlbumRef>>>(emptyMap())
    val albumAliases: StateFlow<Map<String, List<AlbumRef>>> = mutableAlbumAliases.asStateFlow()
    private val mutableRecentlyAdded = MutableStateFlow<List<AddedTrack>>(emptyList())

    /** Files with the newest modification times first; files without one are left out. */
    val recentlyAdded: StateFlow<List<AddedTrack>> = mutableRecentlyAdded.asStateFlow()

    /** Apply a persisted scan snapshot without marking the provider as loading. */
    fun applyCachedTracks(tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) return
        publish(tracks.distinctBy(LocalTrack::id))
        if (mutableState.value != ProviderState.LOADING) {
            mutableState.value = ProviderState.AVAILABLE
        }
    }

    private fun publish(tracks: List<LocalTrack>): List<Track> {
        val withArt = tracks.withCachedEmbeddedArtwork()
        show(withArt)
        return mutableLibraryTracks.value
    }

    private fun show(next: List<LocalTrack>) {
        scanned.value = next
        val tracks = next.map(LocalTrack::toDomain)
        mutableLibraryTracks.value = tracks
        val liveAlbums = tracks.mapNotNull { it.album }.associateBy { it.canonicalId }
        val aliases = next.zip(tracks).flatMap { (row, track) ->
            row.previousAlbumIds.mapNotNull { old -> track.album?.let { old to it } }
        }.groupBy({ it.first }, { it.second }).mapValues { (old, albums) -> (albums + listOfNotNull(liveAlbums[old])).distinctBy { it.canonicalId } }
        mutableAlbumAliases.value = aliases
        onAlbumsRekeyed(aliases)
        mutableRecentlyAdded.value = next.indices
            .mapNotNull { i -> next[i].fileModifiedEpochMs?.let { AddedTrack(tracks[i], it) } }
            .sortedByDescending(AddedTrack::addedAtMs)
            .take(HOME_SHELF_LIMIT)
    }

    /** Cheap pass: attach covers already extracted on a previous run. */
    private fun List<LocalTrack>.withCachedEmbeddedArtwork(): List<LocalTrack> {
        val extractor = embeddedArtwork ?: return this
        return map { track ->
            if (track.artworkUri != null) track
            else extractor.cachedArtworkUri(track.id)?.let { track.copy(artworkUri = it) } ?: track
        }
    }

    /**
     * Embedded cover for one track, extracted now if needed. Updates the library list and the
     * scan cache so rows and later launches show it without reopening the file.
     */
    suspend fun resolveEmbeddedArtwork(track: Track): Artwork? {
        val extractor = embeddedArtwork ?: return null
        track.artwork?.let { return it }
        val source = track.sourceFor(ProviderId.LOCAL) ?: return null
        val location = (source.handle as? PlaybackHandle.Url)?.url ?: source.streamUrl ?: return null
        val uri = extractor.extractArtworkUri(source.providerTrackId, location) ?: return null
        if (applyEmbeddedArtwork(source.providerTrackId, uri)) persistScanned()
        return Artwork(uri)
    }

    /**
     * Background pass over tracks that still have no cover. Sequential and cancellable; a
     * 500-track library over SAF takes a minute or two the first time, then everything is cached.
     */
    suspend fun enrichEmbeddedArtwork() {
        val extractor = embeddedArtwork ?: return
        val pending = scanned.value.filter { it.artworkUri == null }
        if (pending.isEmpty()) return
        var dirty = 0
        for (track in pending) {
            currentCoroutineContext().ensureActive()
            val uri = runCatching { extractor.extractArtworkUri(track.id, track.location) }
                .getOrElse { if (it is CancellationException) throw it else null }
                ?: continue
            if (applyEmbeddedArtwork(track.id, uri)) dirty++
            if (dirty >= PERSIST_EVERY) {
                persistScanned()
                dirty = 0
            }
        }
        if (dirty > 0) persistScanned()
    }

    /** Fill keys after scan without reopening unchanged, fingerprinted files on later scans. */
    suspend fun enrichContentKeys() {
        val reader = contentKeyReader ?: return
        var dirty = 0
        var attempted = 0
        var keyed = 0
        var batchStarted = currentTimeMillis()
        val pending = scanned.value.filter { it.contentKey == null }
        for (track in pending) {
            currentCoroutineContext().ensureActive()
            attempted++
            val key = reader.read(track.location)
            if (key == null) {
                if (attempted % PERSIST_EVERY == 0) {
                    PlaybackTrace.log("ContentKey", "attempted=$attempted keyed=$keyed batchMs=${currentTimeMillis() - batchStarted}")
                    batchStarted = currentTimeMillis()
                }
                continue
            }
            var changed = false
            val next = scanned.value.map { current ->
                if (current.id == track.id && current.location == track.location &&
                    current.contentLength == track.contentLength &&
                    current.fileModifiedEpochMs == track.fileModifiedEpochMs && current.contentKey == null
                ) {
                    changed = true
                    current.copy(contentKey = key)
                } else current
            }
            if (changed) {
                show(next)
                dirty++
                keyed++
            }
            if (attempted % PERSIST_EVERY == 0) {
                PlaybackTrace.log("ContentKey", "attempted=$attempted keyed=$keyed batchMs=${currentTimeMillis() - batchStarted}")
                batchStarted = currentTimeMillis()
            }
            if (dirty >= PERSIST_EVERY) {
                persistScanned()
                dirty = 0
            }
        }
        if (dirty > 0) persistScanned()
        if (pending.isNotEmpty()) PlaybackTrace.log("ContentKey", "complete attempted=$attempted keyed=$keyed finalBatchMs=${currentTimeMillis() - batchStarted}")
    }

    /** Every library file as loudness analysis and its Home sync see it. */
    fun loudnessSubjects(): List<com.universalmusic.player.data.loudness.LoudnessSubject> =
        scanned.value.map { it.loudnessSubject() }

    /** Every library file as the Home sync of track analyses matches it. */
    fun featureSubjects(): List<com.universalmusic.player.data.feature.FeatureSubject> =
        scanned.value.map { it.featureSubject() }

    /** True when [track] is a library file whose tags have not been read yet. */
    fun needsTags(track: Track): Boolean {
        if (tagReader == null) return false
        val id = track.sourceFor(ProviderId.LOCAL)?.providerTrackId ?: return false
        return scanned.value.firstOrNull { it.id == id }?.tagsRead == false
    }

    /**
     * Read the tags of the file behind [track] now (first play), update the library list and the
     * scan cache, and return the track as the library now shows it, including already-read tags.
     */
    suspend fun resolveTags(track: Track): Track? {
        val reader = tagReader ?: return null
        val id = track.sourceFor(ProviderId.LOCAL)?.providerTrackId ?: return null
        val pending = scanned.value.firstOrNull { it.id == id } ?: return null
        if (pending.tagsRead) return mutableLibraryTracks.value.firstOrNull { it.canonicalId == track.canonicalId }
        val tags = reader.read(pending.location) ?: return null
        currentCoroutineContext().ensureActive()
        applyTags(mapOf(pending to tags))
        persistScanned()
        return mutableLibraryTracks.value.firstOrNull { it.canonicalId == track.canonicalId }
    }

    /**
     * Background pass over files whose tags were never read. Sequential and cancellable, like the
     * artwork pass; publishes and persists every [PERSIST_EVERY] files so the list does not
     * rebuild for each one.
     */
    suspend fun enrichTags() {
        val reader = tagReader ?: return
        val pending = scanned.value.filter { !it.tagsRead }
        if (pending.isEmpty()) return
        val batch = linkedMapOf<LocalTrack, LocalTags>()
        suspend fun flush() {
            if (batch.isNotEmpty() && applyTags(batch)) persistScanned()
            batch.clear()
        }
        for (track in pending) {
            currentCoroutineContext().ensureActive()
            val tags = runCatching { reader.read(track.location) }
                .getOrElse { if (it is CancellationException) throw it else null }
                ?: continue
            currentCoroutineContext().ensureActive()
            batch[track] = tags
            if (batch.size >= PERSIST_EVERY) flush()
        }
        flush()
    }

    /** Applies tags only to rows still describing the same unread file the reader opened. */
    private fun applyTags(read: Map<LocalTrack, LocalTags>): Boolean {
        val byId = read.entries.associateBy { it.key.id }
        var changed = false
        val next = scanned.value.map { current ->
            val (opened, tags) = byId[current.id] ?: return@map current
            if (current.tagsRead || current.location != opened.location ||
                current.contentLength != opened.contentLength ||
                current.fileModifiedEpochMs != opened.fileModifiedEpochMs
            ) return@map current
            changed = true
            current.withTags(tags)
        }
        if (changed) show(next)
        return changed
    }

    private fun applyEmbeddedArtwork(trackId: String, uri: String): Boolean {
        var changed = false
        val next = scanned.value.map { track ->
            if (track.id == trackId && track.artworkUri == null) {
                changed = true
                track.copy(artworkUri = uri)
            } else {
                track
            }
        }
        if (!changed) return false
        show(next)
        return true
    }

    private suspend fun persistScanned() {
        val snapshot = scanned.value
        runCatching { cache?.write(configKey(), snapshot) }.logged("Local", "scan snapshot write failed")
    }

    /** Load cache for the current config key, if any. */
    suspend fun hydrateFromCache() {
        val key = configKey()
        val cached = cache?.read(key).orEmpty()
        applyCachedTracks(cached)
    }

    /** Publishes the scan, including retained rows for unavailable configured roots. */
    suspend fun refresh(): List<Track> {
        mutableState.value = ProviderState.LOADING
        return try {
            val started = currentTimeMillis()
            val previous = scanned.value
            val result = source.scanResult(previous)
            val previousById = previous.associateBy(LocalTrack::id)
            val raw = result.tracks.map { track ->
                val old = previousById[track.id]?.takeIf { it.location == track.location }
                val keyed = if (track.contentKey == null && old?.contentKey != null &&
                    track.contentLength != null && track.fileModifiedEpochMs != null &&
                    track.contentLength == old.contentLength && track.fileModifiedEpochMs == old.fileModifiedEpochMs
                ) track.copy(contentKey = old.contentKey) else track
                keyed.withTagsCarriedFrom(old).withAlbumIdentityFrom(old)
            }
            raw.distinctBy(LocalTrack::id)
                .let(::publish)
                .also { published ->
                    persistScanned()
                    mutableScanResult.value = result
                    mutableState.value = if (result.unavailableRoots.isNotEmpty() && result.readableRootCount == 0) ProviderState.UNAVAILABLE else ProviderState.AVAILABLE
                    lastScanStats = LocalScanStats(
                        trackCount = published.size,
                        reused = result.reused,
                        probed = result.probed,
                        elapsedMs = (currentTimeMillis() - started).coerceAtLeast(0),
                    )
                }
        } catch (cancelled: CancellationException) {
            // Keep previous tracks / AVAILABLE when a scan is cancelled by a newer refresh.
            if (mutableLibraryTracks.value.isNotEmpty()) {
                mutableState.value = ProviderState.AVAILABLE
            } else {
                mutableState.value = ProviderState.UNAVAILABLE
            }
            throw cancelled
        } catch (error: Throwable) {
            mutableState.value = ProviderState.UNAVAILABLE
            throw error
        }
    }

    override suspend fun search(query: String): SearchResult {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return SearchResult()
        return SearchResult(tracks = libraryTracks.value.filter { it.matches(needle) })
    }

    override suspend fun getTrack(id: String): Track? {
        val key = localKeyHeartContentKey(id)
        if (key != null) {
            libraryTracks.value.firstOrNull { it.localContentKey == key }?.let { return it }
            return cache?.findByContentKey(configKey(), key)?.firstOrNull()?.toDomain()
        }
        return libraryTracks.value.firstOrNull { track ->
            track.canonicalId == id || track.sourceFor(ProviderId.LOCAL)?.providerTrackId == id
        }
    }

    override suspend fun getAlbum(id: String): Album? = null

    override suspend fun getArtist(id: String): Artist? = null

    override suspend fun getPlaylist(id: String): Playlist? = null

    override suspend fun getStream(track: Track): PlaybackSource? =
        track.sourceFor(ProviderId.LOCAL)?.takeIf(PlaybackSource::isPlayable)

    override suspend fun getCapabilities(): ProviderCapabilities = ProviderCapabilities(
        search = true,
        metadata = true,
        playlists = false,
        library = true,
        playback = true,
        backgroundPlayback = true,
        losslessPlayback = true,
    )

    override suspend fun getLibraryTracks(): List<Track> = libraryTracks.value

    private fun Track.matches(needle: String): Boolean =
        title.lowercase().contains(needle) ||
            artists.any { it.name.lowercase().contains(needle) } ||
            album?.title?.lowercase()?.contains(needle) == true

    private companion object {
        const val PERSIST_EVERY = 20
    }
}

data class LocalScanStats(
    val trackCount: Int,
    val reused: Int,
    val probed: Int,
    val elapsedMs: Long,
)

private fun LocalTrack.toDomain(): Track {
    val artwork = artworkUri?.let(::Artwork)
    val artistRefs = artists
        .filter(String::isNotBlank)
        .distinct()
        .map { ArtistRef(canonicalId = localArtistCanonicalId(it), name = it) }
    val albumRef = album
        ?.takeIf(String::isNotBlank)
        ?.let {
            AlbumRef(
                canonicalId = localAlbumCanonicalId(it, albumArtists, albumGroupKey),
                title = it,
                artwork = artwork,
                year = year,
                artists = splitTagArtists(albumArtist).map { name ->
                    ArtistRef(canonicalId = localArtistCanonicalId(name), name = name)
                },
            )
        }
    val localSource = PlaybackSource(
        provider = ProviderId.LOCAL,
        providerTrackId = id,
        streamUrl = location,
        quality = quality,
        isPlayable = true,
        handle = PlaybackHandle.Url(location),
    )
    return Track(
        canonicalId = "local:$id",
        title = title,
        artists = artistRefs,
        album = albumRef,
        durationMs = durationMs,
        artwork = artwork,
        explicit = explicit,
        isrc = isrc,
        sources = listOf(localSource),
        localContentKey = contentKey,
        trackNumber = trackNumber,
        discNumber = discNumber,
        year = year,
        genre = genre,
        addedAtMs = fileModifiedEpochMs,
    )
}

/** A local file and its modification time, which stands in for when it was added. */
data class AddedTrack(val track: Track, val addedAtMs: Long)
