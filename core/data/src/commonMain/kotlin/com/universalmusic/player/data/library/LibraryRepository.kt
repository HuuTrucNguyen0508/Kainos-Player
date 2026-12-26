package com.universalmusic.player.data.library

import kotlinx.coroutines.CompletableDeferred
import com.universalmusic.player.data.backup.BackupRestoreCounts
import com.universalmusic.player.data.sync.emptyPortableTrack
import com.universalmusic.player.data.cache.MetadataArtworkCache
import com.universalmusic.player.data.cache.putPreservingOnFailure
import com.universalmusic.player.data.cache.withoutHeartedAudioCache
import com.universalmusic.player.data.sync.LocalSyncIdentity
import com.universalmusic.player.data.sync.LocalSyncIdentityIndex
import com.universalmusic.player.data.sync.localSyncIdentity
import com.universalmusic.player.data.sync.localSyncAliases
import com.universalmusic.player.data.sync.localKeyHeartContentKey
import com.universalmusic.player.data.sync.collapseLocalSyncAliases
import com.universalmusic.player.data.sync.isPortableLocalHeartCanonicalId
import com.universalmusic.player.data.sync.HeartAction
import com.universalmusic.player.data.sync.HeartOp
import com.universalmusic.player.data.sync.HeartsSyncDocument
import com.universalmusic.player.data.sync.LOCALFILE_HEART_PREFIX
import com.universalmusic.player.data.sync.beats
import com.universalmusic.player.data.sync.compacted
import com.universalmusic.player.data.sync.favoriteIdsFromOps
import com.universalmusic.player.data.sync.forHeartsSync
import com.universalmusic.player.data.sync.isLocalFileHeartCanonicalId
import com.universalmusic.player.data.sync.isProviderHeartCanonicalId
import com.universalmusic.player.data.sync.isSpotifyHeartCanonicalId
import com.universalmusic.player.data.sync.mergeFavoriteMetadata
import com.universalmusic.player.data.sync.mergeHeartOps
import com.universalmusic.player.data.sync.normalizedLocalFileHeartBasename
import com.universalmusic.player.data.sync.portableFavoriteMetadata
import com.universalmusic.player.data.sync.toLocalFileHeartExport
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.AlbumRef
import com.universalmusic.player.platform.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LibraryRepository(
    private val scope: CoroutineScope? = null,
    private val store: UserLibraryStore? = null,
    private val metadataCache: MetadataArtworkCache? = null,
    private val clock: () -> Long = ::currentTimeMillis,
    private val onFavoriteChanged: ((Track, Boolean) -> Unit)? = null,
    /** A heart put on here by the listener, unlike [onFavoriteChanged], which Home sync and restores fire too. */
    private val onHeartTapped: (Track) -> Unit = {},
    private val deviceIdProvider: () -> String = { "local" },
    private val localTrackCatalog: () -> List<Track> = { emptyList() },
) {
    private val _favorites = MutableStateFlow<Set<String>>(emptySet())
    val favoriteIds: StateFlow<Set<String>> = _favorites.asStateFlow()

    private val _saved = MutableStateFlow<List<Track>>(emptyList())
    val savedTracks: StateFlow<List<Track>> = _saved.asStateFlow()

    private val _recent = MutableStateFlow<List<Track>>(emptyList())
    val recentlyPlayed: StateFlow<List<Track>> = _recent.asStateFlow()

    /**
     * Pins, portable unpins and the last reorder change together through [updatePins], so a sync merge
     * on another thread and a tap cannot overwrite each other's edit.
     */
    private val pinState = MutableStateFlow(HomePinsState(emptyList(), emptyList(), HomePinStamp()))
    private val _homePins = MutableStateFlow<List<PersistedHomePin>>(emptyList())
    val homePins: StateFlow<List<PersistedHomePin>> = _homePins.asStateFlow()

    private var spotifyAccountId: String? = null

    /** The Spotify account that scopes Spotify app hearts here; null when signed out or unknown. */
    val currentSpotifyAccountId: String? get() = spotifyAccountId
    private var heartOps: List<HeartOp> = emptyList()
    private val persistMutex = Mutex()
    private var persistJob: Job? = null

    fun isFavorite(canonicalId: String): Boolean = canonicalId in _favorites.value

    fun isPinned(kind: HomePinKind, targetId: String): Boolean =
        _homePins.value.any { it.kind == kind && it.targetId == targetId }

    fun pinOf(kind: HomePinKind, targetId: String): PersistedHomePin? =
        _homePins.value.firstOrNull { it.kind == kind && it.targetId == targetId }

    /**
     * Applies [transform] atomically; it may run more than once, so it must only compute. Publishing
     * repeats until [homePins] matches the state, so a slower thread cannot leave older pins showing.
     */
    private fun updatePins(transform: (HomePinsState) -> HomePinsState) {
        pinState.update(transform)
        do {
            val pins = pinState.value.pins
            _homePins.value = pins
        } while (pinState.value.pins !== pins)
    }

    /**
     * Add or refresh a Home pin. Does not delete or mutate the underlying playlist/album/folder.
     * Duplicate [kind]+[targetId] updates metadata and keeps position.
     */
    fun pinHome(
        kind: HomePinKind,
        targetId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        providerEntityId: String? = null,
        provider: String? = null,
    ): PersistedHomePin? {
        val trimmedTarget = targetId.trim()
        if (trimmedTarget.isEmpty()) return null
        var result: PersistedHomePin? = null
        updatePins { state ->
            val existing = state.pins.firstOrNull { it.kind == kind && it.targetId == trimmedTarget }
            val pin = PersistedHomePin(
                id = existing?.id ?: newHomePinId(),
                kind = kind,
                targetId = trimmedTarget,
                title = title.trim().ifBlank { existing?.title.orEmpty() }.ifBlank { trimmedTarget },
                subtitle = subtitle ?: existing?.subtitle,
                artworkUrl = artworkUrl ?: existing?.artworkUrl,
                providerEntityId = providerEntityId ?: existing?.providerEntityId,
                provider = provider ?: existing?.provider,
                syncStamp = existing?.syncStamp,
            ).takeIf { it.isValidShape() }
            result = pin
            when {
                pin == null -> state
                existing != null -> state.copy(pins = state.pins.map { if (it.id == existing.id) pin else it }.migratedHomePins())
                else -> state.withAddedPins(listOf(pin))
            }
        }
        if (result != null) schedulePersist()
        return result
    }

    /** Appends new pins; portable ones get a fresh stamp that beats any earlier unpin of the same target. */
    private fun HomePinsState.withAddedPins(added: List<PersistedHomePin>): HomePinsState {
        val stamp = nextStamp()
        val stamped = added.map { if (it.forHomeSync() != null) it.copy(syncStamp = stamp) else it }
        val keys = stamped.mapTo(HashSet()) { pinKey(it.kind, it.targetId) }
        return copy(
            pins = (pins + stamped).migratedHomePins(),
            tombstones = tombstones.filterNot { pinKey(it.kind, it.targetId) in keys },
        )
    }

    private fun HomePinsState.nextStamp(): HomePinStamp {
        val newest = (pins.mapNotNull { it.syncStamp } + tombstones.map { it.stamp } + orderStamp).maxOf { it.revision }
        return HomePinStamp(maxOf(clock(), newest + 1), deviceIdProvider())
    }

    /** Remove the pin only; the playlist/album/folder remains. Unpinning a portable pin is synced. */
    fun unpinHome(pinId: String): Boolean {
        var removed = false
        updatePins { state ->
            val pin = state.pins.firstOrNull { it.id == pinId }
            removed = pin != null
            when {
                pin == null -> state
                pin.forHomeSync() == null -> state.copy(pins = state.pins - pin)
                else -> state.copy(
                    pins = state.pins - pin,
                    tombstones = state.tombstones.filterNot { it.kind == pin.kind && it.targetId == pin.targetId } +
                        HomePinTombstone(pin.kind, pin.targetId, state.nextStamp()),
                )
            }
        }
        if (removed) schedulePersist()
        return removed
    }

    fun unpinHome(kind: HomePinKind, targetId: String): Boolean {
        val pin = pinOf(kind, targetId) ?: return false
        return unpinHome(pin.id)
    }

    fun reorderHomePins(orderedPinIds: List<String>): Boolean = reorderPins { current ->
        val byId = current.associateBy { it.id }
        val reordered = orderedPinIds.mapNotNull { byId[it] }
        val missing = current.filter { it.id !in orderedPinIds }
        if (current.isEmpty() || reordered.size + missing.size != current.size) null
        else (reordered + missing).migratedHomePins()
    }

    fun moveHomePin(pinId: String, delta: Int): Boolean = reorderPins { current ->
        val index = current.indexOfFirst { it.id == pinId }
        val target = if (index < 0) index else (index + delta).coerceIn(0, current.lastIndex)
        if (target == index) null
        else current.toMutableList().apply { add(target, removeAt(index)) }
    }

    /** A reorder that changes the order of portable pins is synced; the newest reorder wins. */
    private fun reorderPins(reorder: (List<PersistedHomePin>) -> List<PersistedHomePin>?): Boolean {
        fun List<PersistedHomePin>.portableOrder() = filter { it.forHomeSync() != null }.map { it.id }
        var changed = false
        updatePins { state ->
            val next = reorder(state.pins)
            changed = next != null
            when {
                next == null -> state
                next.portableOrder() == state.pins.portableOrder() -> state.copy(pins = next)
                else -> state.copy(pins = next, orderStamp = state.nextStamp())
            }
        }
        if (changed) schedulePersist()
        return changed
    }

    /** A guessed album may split into several real tagged albums. Keep all of them pinned. */
    fun remapLocalAlbumPins(replacements: Map<String, List<AlbumRef>>) {
        if (replacements.isEmpty()) return
        var changed = false
        updatePins { state ->
            val pins = state.pins.flatMap { pin ->
                val albums = if (pin.kind == HomePinKind.ALBUM) replacements[pin.targetId] else null
                if (albums.isNullOrEmpty()) listOf(pin) else {
                    albums.mapIndexed { index, album ->
                        pin.copy(id = if (index == 0) pin.id else newHomePinId(), targetId = album.canonicalId,
                            title = album.title, artworkUrl = album.artwork?.url ?: pin.artworkUrl)
                    }
                }
            }.migratedHomePins()
            changed = pins != state.pins
            state.copy(pins = pins)
        }
        if (changed) schedulePersist()
    }

    fun toggleFavorite(track: Track): Boolean {
        val nowFavorite = track.canonicalId !in _favorites.value
        _favorites.update { current ->
            if (nowFavorite) current + track.canonicalId else current - track.canonicalId
        }
        recordHeartOp(track, if (nowFavorite) HeartAction.FAVORITE else HeartAction.UNFAVORITE)
        if (nowFavorite) {
            remember(track)
        } else {
            schedulePersist()
        }
        onFavoriteChanged?.invoke(track, nowFavorite)
        if (nowFavorite) onHeartTapped(track)
        return nowFavorite
    }

    /** Attach or replace a LOCAL hearted-cache source on a remembered track. */
    fun attachHeartedCacheSource(canonicalId: String, source: PlaybackSource) {
        fun merge(track: Track): Track {
            val withoutOld = track.withoutHeartedAudioCache()
            return withoutOld.copy(sources = listOf(source) + withoutOld.sources).withPersistedSourcesOnly()
        }
        _saved.update { current ->
            current.map { if (it.canonicalId == canonicalId) merge(it) else it }
        }
        _recent.update { current ->
            current.map { if (it.canonicalId == canonicalId) merge(it) else it }
        }
        schedulePersist()
    }

    fun stripHeartedCacheSource(canonicalId: String) {
        fun strip(track: Track): Track = track.withoutHeartedAudioCache().withPersistedSourcesOnly()
        _saved.update { current ->
            current.map { if (it.canonicalId == canonicalId) strip(it) else it }
        }
        _recent.update { current ->
            current.map { if (it.canonicalId == canonicalId) strip(it) else it }
        }
        schedulePersist()
    }

    fun remember(track: Track) {
        upsertSavedAndMaybeCache(track, updateRecents = false)
    }

    fun recordPlay(track: Track) {
        upsertSavedAndMaybeCache(track, updateRecents = true)
    }

    private fun upsertSavedAndMaybeCache(track: Track, updateRecents: Boolean) {
        val sanitized = track.withPersistedSourcesOnly()
        val apply: (Track) -> Unit = { enriched ->
            if (updateRecents) {
                _recent.update { current ->
                    listOf(enriched) + current.filterNot { it.canonicalId == enriched.canonicalId }.take(MAX_RECENTS)
                }
            }
            _saved.update { current ->
                listOf(enriched) + current.filterNot { it.canonicalId == enriched.canonicalId }
            }
            schedulePersist()
        }
        apply(sanitized)
        val cache = metadataCache
        val repoScope = scope
        if (cache != null && repoScope != null) {
            repoScope.launch {
                apply(enrichFromCache(sanitized))
            }
        }
    }

    /**
     * Completes once [load] has read the store. Until then nothing is written, so a sync merge
     * or tap that races app startup cannot save a half-empty library over the real file.
     */
    private val loaded = CompletableDeferred<Unit>()

    suspend fun awaitLoaded() = loaded.await()

    init {
        // Nothing on disk to protect (tests, previews): treat as loaded.
        if (store == null) loaded.complete(Unit)
    }

    /**
     * Load disk snapshot, scope Spotify entries to [activeSpotifyAccountId], hydrate artwork from cache.
     * A null id means the account is unverified (offline, /me failed), not disconnected: keep the
     * stored scope. Only [setSpotifyAccountId] on an explicit disconnect or a verified switch drops data.
     */
    suspend fun load(activeSpotifyAccountId: String?) {
        val rawStore = store ?: return
        val raw = rawStore.read().migrated(deviceIdProvider())
        val scoped = activeSpotifyAccountId?.let(raw::scopedToSpotifyAccount) ?: raw
        if (scoped != raw) {
            rawStore.write(scoped)
        }
        applySnapshot(scoped)
        loaded.complete(Unit)
        metadataCache?.evictExpired(clock())
    }

    fun applySnapshot(snapshot: UserLibrarySnapshot) {
        val migrated = snapshot.migrated(deviceIdProvider())
        spotifyAccountId = migrated.spotifyAccountId
        heartOps = migrated.heartOps.compacted()
        _favorites.value = migrated.favoriteIds.toSet()
        _saved.value = migrated.remembered.map { it.toDomain() }
        _recent.value = migrated.recents.map { it.toDomain() }
        updatePins { HomePinsState(migrated.homePins.migratedHomePins(), migrated.homePinTombstones, migrated.homePinOrderStamp) }
    }

    /** Drop Spotify-scoped app data when the signed-in account changes or disconnects. */
    suspend fun setSpotifyAccountId(accountId: String?) {
        check(loaded.isCompleted) { "Storage has not loaded successfully" }
        if (accountId == spotifyAccountId) return
        val scoped = toSnapshot().scopedToSpotifyAccount(accountId)
        applySnapshot(scoped)
        store?.write(scoped)
    }

    fun toSnapshot(): UserLibrarySnapshot {
        val pins = pinState.value
        return UserLibrarySnapshot(
            version = USER_LIBRARY_FORMAT_VERSION,
            spotifyAccountId = spotifyAccountId,
            favoriteIds = _favorites.value.toList().sorted(),
            heartOps = heartOps.compacted(),
            remembered = _saved.value.map { it.toPersisted(clock()) },
            recents = _recent.value.map { it.toPersisted(clock()) },
            homePins = pins.pins.migratedHomePins(),
            homePinTombstones = pins.tombstones,
            homePinOrderStamp = pins.orderStamp,
        )
    }

    fun exportHomePinsSyncDocument(): HomePinsSyncDocument =
        pinState.value.exportForHomeSync(deviceIdProvider(), spotifyAccountId)

    /**
     * Applies a peer's pins (see [mergeHomePinsSync]) and returns this device's document after the merge.
     * A Kainos playlist pin is added only when its playlist is in [livePlaylistIds].
     */
    suspend fun mergeAndPersistHomePins(remote: HomePinsSyncDocument, livePlaylistIds: Set<String>): HomePinsSyncDocument {
        check(loaded.isCompleted) { "Storage has not loaded successfully" }
        persistJob?.cancel()
        persistJob = null
        persistMutex.withLock {
            val account = spotifyAccountId
            updatePins { local ->
                mergeHomePinsSync(local, remote, account) {
                    it.kind != HomePinKind.KAINOS_PLAYLIST || it.targetId in livePlaylistIds
                }
            }
            store?.write(toSnapshot())
        }
        return exportHomePinsSyncDocument()
    }

    fun exportHeartsSyncDocument(): HeartsSyncDocument {
        val favorites = _favorites.value
        val deviceId = deviceIdProvider()
        val now = clock()
        // Spotify app hearts travel only under a known account; the receiver and the hub's
        // reply drop them unless the peer is signed into that same account.
        val account = spotifyAccountId
        fun exportsProviderHeart(id: String) =
            id.startsWith("yt:") || (account != null && isSpotifyHeartCanonicalId(id))
        val providerMeta = _saved.value
            .filter { it.canonicalId in favorites && exportsProviderHeart(it.canonicalId) }
            .mapNotNull { it.toPersisted(0).forHeartsSync() }
        val providerOps = heartOps.compacted().mapNotNull { op ->
            when {
                op.canonicalId.startsWith("yt:") -> op
                !exportsProviderHeart(op.canonicalId) || (op.spotifyAccountId ?: account) != account -> null
                else -> op.copy(spotifyAccountId = account)
            }
        }
        val localOpsById = heartOps.compacted().associateBy { it.canonicalId }
        val localExports = _saved.value
            .filter { it.canonicalId.startsWith("local:") }
            .mapNotNull { track ->
                val op = localOpsById[track.canonicalId]
                    ?: (if (track.canonicalId in favorites) HeartOp(track.canonicalId, HeartAction.FAVORITE, now, deviceId) else null)
                    ?: return@mapNotNull null
                currentLocalTrack(track).copy(canonicalId = track.canonicalId).toPersisted(0).toLocalFileHeartExport(op.deviceId, op.revision)
                    ?.let { (portableOp, metadata) -> portableOp.copy(action = op.action) to metadata }
            }
        val pendingLocalFileMeta = _saved.value
            .filter { it.canonicalId in favorites && isPortableLocalHeartCanonicalId(it.canonicalId) }
            .mapNotNull { it.toPersisted(0).forHeartsSync() }
        val pendingLocalFileOps = heartOps.compacted().filter { isPortableLocalHeartCanonicalId(it.canonicalId) }
        // A first-seen unheart has no remembered track. Its persisted identity is
        // enough to keep the tombstone portable without adding a Library row.
        val rememberedIds = _saved.value.mapTo(HashSet()) { it.canonicalId }
        val localTombstones = heartOps.compacted().mapNotNull { op ->
            if (op.action != HeartAction.UNFAVORITE || !op.canonicalId.startsWith("local:")) return@mapNotNull null
            if (op.canonicalId in rememberedIds) return@mapNotNull null
            val identity = op.localSyncIdentity() ?: return@mapNotNull null
            val portableId = identity.portableId ?: return@mapNotNull null
            op.copy(canonicalId = portableId, localIdentity = identity)
        }
        val localfileOps = localExports.map { it.first } + localTombstones + pendingLocalFileOps
        val localfileMeta = localExports.filter { it.first.action == HeartAction.FAVORITE }.map { it.second } + pendingLocalFileMeta
        val opsById = LinkedHashMap<String, HeartOp>()
        for (op in providerOps + localfileOps) {
            val existing = opsById[op.canonicalId]
            if (existing == null || op.revision > existing.revision ||
                (op.revision == existing.revision && op.deviceId > existing.deviceId)
            ) {
                opsById[op.canonicalId] = op
            }
        }
        return HeartsSyncDocument(
            deviceId = deviceId,
            spotifyAccountId = spotifyAccountId,
            ops = opsById.values.toList().collapseLocalSyncAliases(
                localfileMeta.mapNotNull { it.localSyncIdentity() } + localfileOps.mapNotNull { it.localSyncIdentity() },
            ),
            favoritesMetadata = (providerMeta + localfileMeta).portableFavoriteMetadata(),
        )
    }

    /**
     * Merge a remote hearts document into local state, persist under [persistMutex], and
     * fire [onFavoriteChanged] for favorite deltas so hearted-audio cache stays aligned.
     *
     * Portable [localfile:] hearts are kept until [rematchPortableLocalFileHearts] maps them
     * onto device `local:` tracks after the file is present.
     */
    suspend fun mergeAndPersistSyncState(remote: HeartsSyncDocument): HeartsSyncDocument {
        check(loaded.isCompleted) { "Storage has not loaded successfully" }
        persistJob?.cancel()
        persistJob = null
        val deltas = mutableListOf<Pair<Track, Boolean>>()
        persistMutex.withLock {
            val before = _favorites.value
            val deviceTracks = (localTrackCatalog() + _saved.value)
                .filter { it.canonicalId.startsWith("local:") }
                .distinctBy { it.canonicalId }
            val deviceIndex = LocalSyncIdentityIndex(deviceTracks)
            val deviceById = deviceTracks.associateBy { it.canonicalId }
            val known = (_saved.value + deviceTracks).mapNotNull { it.toPersisted(0).localSyncIdentity() } +
                heartOps.mapNotNull { it.localSyncIdentity() } + remote.ops.mapNotNull { it.localSyncIdentity() } +
                remote.favoritesMetadata.mapNotNull { it.localSyncIdentity() }
            val aliases = localSyncAliases(known)
            fun canonicalMetadata(track: PersistedTrack): PersistedTrack = aliases[track.canonicalId]?.let {
                track.copy(canonicalId = it, localContentKey = localKeyHeartContentKey(it))
            } ?: track
            val wireOps = mergeHeartOps(
                localOps = heartOps.collapseLocalSyncAliases(known),
                remoteOps = remote.ops.collapseLocalSyncAliases(known),
                localSpotifyAccountId = spotifyAccountId,
                remoteSpotifyAccountId = remote.spotifyAccountId,
            )
            val mergedOps = wireOps.map { op ->
                // Resolve wire aliases before publishing or saving. A later rematch may
                // suspend or fail, leaving both ids visible for the same device track.
                val match = if (isPortableLocalHeartCanonicalId(op.canonicalId)) {
                    op.localSyncIdentity()?.let(deviceIndex::match)
                } else null
                if (match == null) op else op.copy(
                    canonicalId = match.canonicalId,
                    localIdentity = match.localSyncIdentity()?.let {
                        it.copy(contentKey = it.contentKey ?: op.localSyncIdentity()?.contentKey)
                    },
                )
            }.compacted()
            val opFavorites = mergedOps.favoriteIdsFromOps()
            val opIds = mergedOps.mapTo(HashSet()) { it.canonicalId }
            val localOnlyFavorites = before.filter {
                it.startsWith("local:") && it !in opIds
            }
            val after = opFavorites + localOnlyFavorites

            val localRemembered = _saved.value.map { canonicalMetadata(it.toPersisted(clock())) }
            val mergedMeta = mergeFavoriteMetadata(
                local = localRemembered,
                remote = remote.favoritesMetadata.map(::canonicalMetadata),
                favoriteIds = after + wireOps.favoriteIdsFromOps(),
            ).map { persisted ->
                val match = if (isPortableLocalHeartCanonicalId(persisted.canonicalId)) {
                    persisted.localSyncIdentity()?.let(deviceIndex::match)
                } else null
                if (match == null) persisted else persisted.copy(canonicalId = match.canonicalId)
            }.filter { it.canonicalId in after }
            val rememberedById = LinkedHashMap<String, Track>()
            for (track in _saved.value) {
                rememberedById[track.canonicalId] = track
            }
            for (persisted in mergedMeta) {
                val existing = rememberedById[persisted.canonicalId] ?: deviceById[persisted.canonicalId]
                rememberedById[persisted.canonicalId] = if (existing != null) {
                    // Keep local cache sources; overlay portable metadata fields.
                    existing.copy(
                        title = persisted.title.ifBlank { existing.title },
                        artists = if (persisted.artists.isNotEmpty()) {
                            persisted.toDomain().artists
                        } else {
                            existing.artists
                        },
                        album = persisted.toDomain().album ?: existing.album,
                        durationMs = persisted.durationMs ?: existing.durationMs,
                        artwork = persisted.artworkUrl?.let(::Artwork) ?: existing.artwork,
                        explicit = persisted.explicit || existing.explicit,
                        isrc = persisted.isrc ?: existing.isrc,
                        localContentKey = persisted.localContentKey ?: existing.localContentKey,
                        sources = existing.sources,
                    ).withPersistedSourcesOnly()
                } else {
                    persisted.toDomain().withPersistedSourcesOnly()
                }
            }
            // Keep non-favorite remembered rows (history); ensure every favorite has metadata when known.
            val nextSaved = buildList {
                addAll(rememberedById.values)
                val have = rememberedById.keys
                for (id in after) {
                    if (id in have) continue
                    val persisted = mergedMeta.firstOrNull { it.canonicalId == id }
                        ?: deviceById[id]?.toPersisted(clock())
                        ?: continue
                    add(persisted.toDomain().withPersistedSourcesOnly())
                }
            }.distinctBy { it.canonicalId }

            heartOps = mergedOps
            _favorites.value = after
            _saved.value = nextSaved

            for (id in after - before) {
                val track = nextSaved.firstOrNull { it.canonicalId == id } ?: continue
                deltas += track to true
            }
            for (id in before - after) {
                val track = rememberedById[id]
                    ?: _recent.value.firstOrNull { it.canonicalId == id }
                    ?: continue
                deltas += track to false
            }

            if (loaded.isCompleted) store?.write(toSnapshot())
        }
        for ((track, nowFavorite) in deltas) {
            onFavoriteChanged?.invoke(track, nowFavorite)
        }
        return exportHeartsSyncDocument()
    }

    /**
     * When a [localfile:] heart's basename matches a unique library track, apply the winning heart or unheart to
     * that `local:` id and drop the portable operation. [uniqueLocalTracksByBasenameLower] must
     * only contain basenames with exactly one library match.
     */
    suspend fun rematchPortableLocalFileHearts(
        uniqueLocalTracksByBasenameLower: Map<String, Track>,
        localTracks: List<Track> = uniqueLocalTracksByBasenameLower.values.toList(),
    ): Int {
        val index = LocalSyncIdentityIndex(localTracks)
        val present = localTracks.mapTo(HashSet()) { it.canonicalId }
        val deltas = mutableListOf<Pair<Track, Boolean>>()
        var rematched = 0
        persistMutex.withLock {
            val favorites = _favorites.value.toMutableSet()
            val portableOps = heartOps.compacted().filter {
                isPortableLocalHeartCanonicalId(it.canonicalId) || (it.canonicalId.startsWith("local:") && it.canonicalId !in present)
            }
            if (portableOps.isEmpty()) return@withLock
            var ops = heartOps
            val saved = _saved.value.toMutableList()
            for (portableOp in portableOps) {
                val portableId = portableOp.canonicalId
                val metadataIdentity = saved.firstOrNull { it.canonicalId == portableId }?.toPersisted(0)?.localSyncIdentity()
                val identity = portableOp.localSyncIdentity() ?: metadataIdentity ?: continue
                val match = index.match(identity) ?: continue
                val wasFavorite = match.canonicalId in favorites
                favorites.remove(portableId)
                val localOp = ops.compacted().firstOrNull { it.canonicalId == match.canonicalId }
                val mapped = portableOp.copy(canonicalId = match.canonicalId, localIdentity = match.localSyncIdentity()?.let {
                    it.copy(contentKey = it.contentKey ?: identity.contentKey)
                })
                val winning = if (localOp != null && localOp.beats(mapped)) localOp else mapped
                if (winning.action == HeartAction.FAVORITE) favorites.add(match.canonicalId)
                else favorites.remove(match.canonicalId)
                ops = (ops.filterNot { it.canonicalId == portableId || it.canonicalId == match.canonicalId } + winning).compacted()
                saved.removeAll { it.canonicalId == portableId && it.canonicalId != match.canonicalId }
                if (saved.none { it.canonicalId == match.canonicalId }) saved += match
                saved.firstOrNull { it.canonicalId == portableId }?.let { deltas += it to false }
                val nowFavorite = match.canonicalId in favorites
                if (wasFavorite != nowFavorite) deltas += match to nowFavorite
                rematched += 1
            }
            heartOps = ops
            _favorites.value = favorites
            _saved.value = saved.distinctBy { it.canonicalId }
            if (loaded.isCompleted) store?.write(toSnapshot())
        }
        for ((track, nowFavorite) in deltas) {
            onFavoriteChanged?.invoke(track, nowFavorite)
        }
        return rematched
    }

    private fun currentLocalTrack(track: Track): Track {
        val catalog = localTrackCatalog()
        catalog.firstOrNull { it.canonicalId == track.canonicalId }?.let { return it }
        val identity = track.localSyncIdentity() ?: return track
        return LocalSyncIdentityIndex(catalog).match(identity) ?: track
    }

    private fun recordHeartOp(track: Track, action: HeartAction) {
        val canonicalId = track.canonicalId
        val op = HeartOp(
            canonicalId = canonicalId,
            action = action,
            revision = maxOf(clock(), (heartOps.maxOfOrNull { it.revision } ?: 0L) + 1),
            deviceId = deviceIdProvider(),
            spotifyAccountId = if (canonicalId.startsWith("spotify:")) spotifyAccountId else null,
            localIdentity = currentLocalTrack(track).localSyncIdentity(),
        )
        heartOps = (heartOps + op).compacted()
    }

    suspend fun flush() {
        if (!loaded.isCompleted) return
        persistJob?.cancel()
        persistJob = null
        persistMutex.withLock { store?.write(toSnapshot()) }
    }

    private fun schedulePersist() {
        val store = store ?: return
        val scope = scope ?: return
        if (!loaded.isCompleted) return
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            persistMutex.withLock {
                store.write(toSnapshot())
            }
        }
    }

    private suspend fun enrichFromCache(track: Track): Track {
        val cache = metadataCache ?: return track
        val persisted = track.toPersisted(clock())
        val entry = cache.putPreservingOnFailure(persisted, clock())
        val art = entry.artworkLocalUri ?: entry.track.artworkUrl ?: track.artwork?.url
        return track.copy(
            artwork = art?.let { url -> track.artwork?.copy(url = url) ?: Artwork(url) },
            sources = track.withPersistedSourcesOnly().sources,
        )
    }

    /** Every heart in portable form for a backup file: no `local:` ids, paths or stream URLs. */
    fun backupHearts(): List<PersistedTrack> {
        val savedById = _saved.value.associateBy { it.canonicalId }
        val catalogById = localTrackCatalog().associateBy { it.canonicalId }
        val opsById = heartOps.associateBy { it.canonicalId }
        return _favorites.value.sorted().mapNotNull { id ->
            val track = savedById[id] ?: catalogById[id]
            when {
                id.startsWith("local:") -> track?.let { currentLocalTrack(it).copy(canonicalId = id) }
                    ?.toPersisted(0)?.toLocalFileHeartExport(deviceId = "", revision = 0)?.second
                isProviderHeartCanonicalId(id) -> track?.toPersisted(0)?.forHeartsSync() ?: emptyPortableTrack(id)
                isPortableLocalHeartCanonicalId(id) -> (track?.toPersisted(0)
                    ?: opsById[id]?.localSyncIdentity()?.basename?.let { name ->
                        PersistedTrack(id, title = name, sources = listOf(PersistedSource(ProviderId.LOCAL.name, name)))
                    })?.forHeartsSync()
                else -> null
            }
        }.distinctBy { it.canonicalId }
    }

    /**
     * Adds each heart in [hearts] that is not hearted here yet and never removes one. A portable local heart
     * maps onto the matching library file when there is one; otherwise it waits for the file. Spotify hearts
     * apply only when this device is signed in to [backupSpotifyAccountId]. With [apply] false nothing changes.
     */
    suspend fun restoreBackupHearts(
        hearts: List<PersistedTrack>,
        backupSpotifyAccountId: String?,
        apply: Boolean,
    ): BackupRestoreCounts {
        check(loaded.isCompleted) { "Storage has not loaded successfully" }
        if (!apply) return planBackupHearts(hearts, backupSpotifyAccountId).counts
        persistJob?.cancel()
        persistJob = null
        val plan = persistMutex.withLock {
            val plan = planBackupHearts(hearts, backupSpotifyAccountId)
            val savedIds = _saved.value.mapTo(HashSet()) { it.canonicalId }
            for ((track, identity) in plan.added) {
                heartOps = (heartOps + HeartOp(
                    canonicalId = track.canonicalId,
                    action = HeartAction.FAVORITE,
                    revision = maxOf(clock(), (heartOps.maxOfOrNull { it.revision } ?: 0L) + 1),
                    deviceId = deviceIdProvider(),
                    spotifyAccountId = if (isSpotifyHeartCanonicalId(track.canonicalId)) spotifyAccountId else null,
                    localIdentity = identity,
                )).compacted()
            }
            _favorites.value = _favorites.value + plan.added.map { it.first.canonicalId }
            _saved.value = plan.added.map { it.first }.filter { it.canonicalId !in savedIds } + _saved.value
            store?.write(toSnapshot())
            plan
        }
        for ((track, _) in plan.added) onFavoriteChanged?.invoke(track, true)
        return plan.counts
    }

    private class BackupHeartsPlan(val added: List<Pair<Track, LocalSyncIdentity?>>, val counts: BackupRestoreCounts)

    private fun planBackupHearts(hearts: List<PersistedTrack>, backupSpotifyAccountId: String?): BackupHeartsPlan {
        val deviceTracks = (localTrackCatalog() + _saved.value)
            .filter { it.canonicalId.startsWith("local:") }
            .distinctBy { it.canonicalId }
        val index = LocalSyncIdentityIndex(deviceTracks)
        val favorites = _favorites.value.toMutableSet()
        val added = mutableListOf<Pair<Track, LocalSyncIdentity?>>()
        var already = 0
        var spotifySkipped = 0
        for (portable in hearts.mapNotNull { it.forHeartsSync() }) {
            val id = portable.canonicalId
            if (isSpotifyHeartCanonicalId(id) && (spotifyAccountId == null || spotifyAccountId != backupSpotifyAccountId)) {
                spotifySkipped += 1
                continue
            }
            val identity = portable.localSyncIdentity()
            val match = if (isPortableLocalHeartCanonicalId(id)) identity?.let(index::match) else null
            val track = match ?: portable.toDomain().withPersistedSourcesOnly()
            if (!favorites.add(track.canonicalId)) {
                already += 1
                continue
            }
            added += track to (match?.let { currentLocalTrack(it).localSyncIdentity() } ?: identity)
        }
        return BackupHeartsPlan(added, BackupRestoreCounts(heartsAdded = added.size, heartsAlready = already, spotifySkipped = spotifySkipped))
    }

    /**
     * Appends each portable pin in [pins] whose kind and target are not pinned yet, after the current pins.
     * Kainos playlist pins need their playlist in [livePlaylistIds]; Spotify pins need [backupSpotifyAccountId]
     * to be this device's account. With [apply] false nothing changes.
     */
    suspend fun restoreBackupPins(
        pins: List<PersistedHomePin>,
        backupSpotifyAccountId: String?,
        livePlaylistIds: Set<String>,
        apply: Boolean,
    ): BackupRestoreCounts {
        check(loaded.isCompleted) { "Storage has not loaded successfully" }
        val current = _homePins.value
        val pinned = current.mapTo(HashSet()) { pinKey(it.kind, it.targetId) }
        val usedIds = current.mapTo(HashSet()) { it.id }
        val added = mutableListOf<PersistedHomePin>()
        var already = 0
        var spotifySkipped = 0
        for (pin in pins.portableForHomeSync()) {
            if (pin.isSpotifyPlaylistPin() && (spotifyAccountId == null || spotifyAccountId != backupSpotifyAccountId)) {
                spotifySkipped += 1
                continue
            }
            if (pin.kind == HomePinKind.KAINOS_PLAYLIST && pin.targetId !in livePlaylistIds) continue
            if (!pinned.add(pinKey(pin.kind, pin.targetId))) {
                already += 1
                continue
            }
            added += if (usedIds.add(pin.id)) pin else pin.copy(id = newHomePinId())
        }
        if (apply && added.isNotEmpty()) {
            updatePins { it.withAddedPins(added) }
            flush()
        }
        return BackupRestoreCounts(pinsAdded = added.size, pinsAlready = already, spotifySkipped = spotifySkipped)
    }

    companion object {
        const val MAX_RECENTS = 40
        private const val PERSIST_DEBOUNCE_MS = 250L
    }
}
