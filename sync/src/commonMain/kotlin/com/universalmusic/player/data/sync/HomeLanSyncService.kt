package com.universalmusic.player.data.sync

import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.session.ListeningExchangeStore
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.platform.DeviceIdentity
import com.universalmusic.player.platform.DeviceIdentityResetException
import com.universalmusic.player.platform.HUB_PIN_MISMATCH
import com.universalmusic.player.platform.HomeLanHubConfig
import com.universalmusic.player.platform.PlaybackTrace
import com.universalmusic.player.platform.currentTimeMillis
import com.universalmusic.player.platform.homeLanHubAutostartEnabled
import com.universalmusic.player.platform.setHomeLanHubAutostart
import com.universalmusic.player.platform.homeLanDeviceName
import com.universalmusic.player.platform.homeLanPairingAddress
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.platform.scheduleBackgroundListeningDelivery
import com.universalmusic.player.platform.secureRandomBytes
import com.universalmusic.player.platform.withVaultSyncForeground
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

const val HOME_LAN_REPAIR_NOTICE = "Pair again to keep syncing"
const val HOME_LAN_IDENTITY_CHANGED = "This PC's identity changed. Pair again."
const val HOME_LAN_NOT_TRUSTED = "This PC no longer trusts this device. Pair again."
const val HOME_LAN_RESET_PENDING = "Identity reset is incomplete. Home sync is stopped and existing pairings are blocked. Retry Reset identity."

/**
 * Coordinates home-LAN hearts + playlist metadata + vault sync.
 * Platform wires hub/client/vault factories. Playlist sync never auto-copies audio.
 */
class HomeLanSyncService(
    private val scope: CoroutineScope,
    private val settings: () -> AppSettings,
    private val updateSettings: suspend ((AppSettings) -> AppSettings) -> Unit,
    private val library: LibraryRepository,
    private val playlists: KainosPlaylistRepository,
    private val hubFactory: (HomeLanHubConfig) -> HomeLanSyncHub,
    private val clientFactory: (PairedPeer) -> HomeLanSyncClient,
    private val pairingClientFactory: (HubEndpoint, CertFingerprint) -> HomeLanPairingClient,
    private val identity: DeviceIdentity,
    private val vaultStore: HomeLanVaultStore,
    /** This device's hearted audio cache as Home sync copies it; null leaves cached audio out of sync. */
    private val cachedAudio: com.universalmusic.player.data.cache.CachedAudioCopies? = null,
    /** Loudness measurements; the PC's reach a phone, which cannot measure. Null leaves them out of sync. */
    private val loudness: LoudnessSyncPort? = null,
    /** Per-track EQ curves and edits; the PC's analyses reach a phone, and edits go both ways. Null leaves them out of sync. */
    private val eq: EqSyncPort? = null,
    /** Track analyses; the PC's and the server's reach a phone, which cannot run them. Null leaves them out of sync. */
    private val features: FeatureSyncPort? = null,
    private val refreshLocalLibrary: suspend () -> Unit,
    private val rematchLocalHearts: suspend () -> Int = { 0 },
    private val rematchPlaylistLocals: suspend () -> Int = { 0 },
    private val clock: () -> Long = ::currentTimeMillis,
    private val isDesktop: Boolean = platformLabel() == "Linux",
    /** The port this device's own hub listens on; a remote hub's port lives in its [PairedPeer]. */
    private val hubPort: Int = HOME_LAN_SYNC_DEFAULT_PORT,
    private val hubBrowser: HubBrowser = platformHubBrowser(),
    private val deviceName: () -> String = ::homeLanDeviceName,
    /** This PC's address on the home network, for its pairing QR code. */
    private val lanAddress: () -> String? = ::homeLanPairingAddress,
    private val pairingPollMs: Long = 1_000,
    private val configureHubAutostart: (Boolean) -> Unit = ::setHomeLanHubAutostart,
    private val hubAutostartEnabled: () -> Boolean? = ::homeLanHubAutostartEnabled,
    /** This device's listening rows; null turns the listening exchange off in both directions. */
    private val listening: ListeningExchangeStore? = null,
    private val openListeningHub: suspend (PairedPeer) -> ListeningHubClient = ::openPairedListeningHub,
    private val retryListeningInProcess: () -> Boolean = { true },
    private val scheduleListeningDelivery: suspend () -> Unit = ::scheduleBackgroundListeningDelivery,
    private val isAppForeground: () -> Boolean = { true },
    private val onForegroundListeningCompleted: () -> Unit = {},
    /** Where skipped copies are kept; the default forgets them when the process ends. */
    skipStore: HomeSyncSkipStore = MemoryHomeSyncSkipStore(),
    /** When the local library was last scanned to completion; null when unknown. */
    private val lastLocalScanAtMs: () -> Long? = { null },
    /** A Sync now rescans the local library only when the last scan is older than this. */
    private val localScanFreshMs: Long = LOCAL_SCAN_FRESH_MS,
    /** A resume syncs again only after this long, unless hearts, playlists or pins changed here. */
    private val foregroundSyncIntervalMs: Long = FOREGROUND_SYNC_INTERVAL_MS,
    private val requireLocalHubOwnership: suspend () -> Unit = {},
) : HomeLanSyncController {
    private val _status = MutableStateFlow(HomeLanSyncStatus())
    override val status: StateFlow<HomeLanSyncStatus> = _status.asStateFlow()

    private val _trust = MutableStateFlow(HomeLanTrust())
    override val trust: StateFlow<HomeLanTrust> = _trust.asStateFlow()

    private val pairingHost = PairingHost(
        hubFingerprint = identity::fingerprint,
        hubDeviceId = { settings().homeLanSyncDeviceId.orEmpty() },
        onPaired = ::trustPeer,
        clock = clock,
        isAvailable = { !resetBlocked() },
    )
    override val incomingPairing: StateFlow<PairingAttempt?> = pairingHost.incoming

    private var hub: HomeLanSyncHub? = null
    private var hubStopGeneration = 0L
    private val mutex = Mutex()
    private val identityResetMutex = Mutex()
    private val pairingAttemptGeneration = MutableStateFlow(0L)
    private val autostartMutex = Mutex()
    private var pairingExpiryJob: Job? = null

    private val listeningDelivery = listening?.let { store ->
        ListeningDelivery(
            store = store,
            target = { if (resetBlocked()) null else settings().listeningDeliveryTarget(isDesktop, identity.fingerprint()) },
            connect = openListeningHub,
            clock = clock,
            onRefused = { _status.update { it.copy(lastError = HOME_LAN_NOT_TRUSTED) } },
        )
    }
    private val listeningRunner = listeningDelivery?.let {
        ListeningDeliveryRunner(scope, it, retryListeningInProcess, scheduleListeningDelivery,
            isAppForeground = isAppForeground, onForegroundExchangeCompleted = onForegroundListeningCompleted)
    }

    private val resolutionLock = Any()
    private var resolutionGeneration = 0L

    private val skips = CopySkips(skipStore, clock)

    /** When the last sync finished and what hearts, playlists and pins looked like then. */
    private class SyncMark(val atMs: Long, val local: Any)

    @kotlin.concurrent.Volatile
    private var lastSyncMark: SyncMark? = null

    private fun localSyncState(): Any =
        Triple(library.favoriteIds.value, playlists.playlists.value, library.homePins.value)

    private data class ResolutionSource(
        val target: PairedPeer,
        val generation: Long,
        val role: HomeLanSyncRole,
    )

    private fun livePlaylistIds(): Set<String> = playlists.playlists.value.mapTo(HashSet()) { it.id }

    private fun resolutionSource(target: PairedPeer) = synchronized(resolutionLock) {
        ResolutionSource(target, resolutionGeneration, _status.value.role)
    }

    private fun isCurrent(source: ResolutionSource): Boolean = synchronized(resolutionLock) {
        !resetBlocked() && resolutionGeneration == source.generation &&
            _status.value.enabled && _status.value.role == source.role &&
            (if (shouldRunHub(source.role)) syncTarget() else _trust.value.hub) == source.target
    }

    private fun invalidateResolution() = synchronized(resolutionLock) {
        resolutionGeneration++
        _status.update { it.copy(
            pendingPlan = null,
            pendingTransfers = emptyList(),
            pendingConflicts = emptyList(),
            pendingCachedAudio = emptyList(),
            skippedCopies = emptyList(),
        ) }
        // A new pairing or role syncs on the next resume.
        lastSyncMark = null
    }

    fun hydrateFromSettings(current: AppSettings) = synchronized(resolutionLock) {
        invalidateResolution()
        _trust.value = if (resetBlocked()) HomeLanTrust() else current.trust()
        _status.update {
            it.copy(
                enabled = current.homeLanSyncEnabled,
                role = current.homeLanSyncRole,
                lastSyncAtMs = current.homeLanSyncLastAtMs,
                lastError = if (current.homeLanSyncIdentityResetPending) HOME_LAN_RESET_PENDING else current.homeLanSyncLastError,
                lastDetail = current.homeLanSyncLastDetail,
            )
        }
    }

    suspend fun setHubAutostartEnabled(enabled: Boolean): Result<Unit> = autostartMutex.withLock {
        setHubAutostartLocked(enabled)
    }

    suspend fun reconcileHubAutostart(hubOnly: Boolean) = autostartMutex.withLock {
        val runHub = shouldRunHub()
        if (settings().homeLanSyncHubAutostart && (!hubOnly || runHub)) {
            setHubAutostartLocked(runHub)
        }
    }

    private suspend fun setHubAutostartLocked(enabled: Boolean): Result<Unit> {
        if (enabled && !shouldRunHub()) {
            val refused = IllegalStateException("This device syncs through another hub, so it starts no hub at login.")
            _status.update { it.copy(hubAutostartError = refused.message) }
            return Result.failure(refused)
        }
        val configured = try {
            configureHubAutostart(enabled)
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        val observed = try {
            Result.success(hubAutostartEnabled())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        val failure = configured.exceptionOrNull() ?: observed.exceptionOrNull()
            ?: observed.getOrNull()?.takeIf { it != enabled }?.let {
                IllegalStateException("Start at login did not change. Try again.")
            }
        val message = failure?.let { "Could not update hub login startup: ${it.message ?: it.toString()}" }
        observed.getOrNull()?.let { actual ->
            if (settings().homeLanSyncHubAutostart != actual) {
                updateSettings { it.copy(homeLanSyncHubAutostart = actual) }
            }
        }
        _status.update { it.copy(hubAutostartError = message) }
        return failure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    override suspend fun enable(enabled: Boolean) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        invalidateResolution()
        withContext(scope.coroutineContext.job) {
            mutex.withLock {
                caller.ensureActive()
                updateSettings { it.copy(homeLanSyncEnabled = enabled) }
                _status.update { it.copy(enabled = enabled) }
                if (!enabled) stopHubLocked()
            }
            if (enabled) startHubIfNeeded()
        }
        caller.ensureActive()
    }

    override suspend fun setRole(role: HomeLanSyncRole) {
        require(isDesktop) { "Only a PC chooses whether it is the hub" }
        val caller = currentCoroutineContext()
        caller.ensureActive()
        withContext(scope.coroutineContext.job) {
            autostartMutex.withLock {
                mutex.withLock {
                    caller.ensureActive()
                    if (!shouldRunHub(role)) prepareDesktopClientRole()
                    invalidateResolution()
                    updateSettings { it.copy(homeLanSyncRole = role) }
                    _status.update { it.copy(role = role, lastError = null, hubAutostartError = null) }
                    if (!shouldRunHub(role)) stopHubLocked()
                    reconcileTrust()
                }
                if (shouldRunHub(role)) startHubIfNeeded()
            }
        }
        caller.ensureActive()
    }

    /** Runs with both the autostart and sync mutexes held, before committing the role. */
    private suspend fun prepareDesktopClientRole() {
        if (!isDesktop) return
        requireLocalHubOwnership()
        if (settings().homeLanSyncHubAutostart || observedHubAutostart()) {
            setHubAutostartLocked(false).getOrThrow()
        }
    }

    private fun observedHubAutostart(): Boolean = try {
        hubAutostartEnabled() == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The owner lock still prevents an unmanaged process from serving during the switch.
        false
    }

    override fun discoverHubs(): Flow<DiscoveredHub> {
        val own = identity.fingerprint()
        return hubBrowser.browse().filter { CertFingerprint.parse(it.fp).let { fp -> fp != null && fp != own } }
    }

    override fun pairingLink(): String? {
        if (!_status.value.hubListening) return null
        val deviceId = settings().homeLanSyncDeviceId ?: return null
        val host = lanAddress() ?: return null
        return hubPairingLink(DiscoveredHub(identity.fingerprint().hex, deviceId, host, hubPort, "Kainos on ${deviceName()}"))
    }

    override suspend fun pairWith(hub: DiscoveredHub): HubPairingSession {
        val generation = mutex.withLock {
            check(!resetBlocked()) { HOME_LAN_RESET_PENDING }
            pairingAttemptGeneration.value
        }
        val pin = CertFingerprint.parse(hub.fp) ?: error("${hub.name} advertised no valid certificate fingerprint")
        val own = identity.fingerprint()
        val deviceId = ensureDeviceId()
        val client = pairingClientFactory(hub.endpoint, pin)
        var attemptId: String? = null
        try {
            val nonce = secureRandomBytes(PAIRING_NONCE_BYTES)
            val started = client.start(PairStartRequest(deviceId, deviceName(), pairingCommit(nonce).toHex()))
            attemptId = started.attemptId
            val hubNonce = started.nonceHex.hexBytes(PAIRING_NONCE_BYTES) ?: error("${hub.name} sent a malformed nonce")
            client.reveal(PairRevealRequest(started.attemptId, nonce.toHex()))
            PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "pairing code ready for ${hub.endpoint}")
            return PhonePairing(started.attemptId, hub, pairingCode(pin, own, hubNonce, nonce), pin, client, generation)
        } catch (err: Throwable) {
            withContext(NonCancellable) {
                withTimeoutOrNull(3_000) { attemptId?.let { runCatching { client.cancel(it) } } }
            }
            client.close()
            throw err
        }
    }

    private inner class PhonePairing(
        override val attemptId: String,
        override val hub: DiscoveredHub,
        override val code: PairingCode,
        private val pin: CertFingerprint,
        private val client: HomeLanPairingClient,
        private val generation: Long,
    ) : HubPairingSession {
        override suspend fun confirm(): PairedPeer = try {
            checkCurrentIdentity()
            client.confirm(attemptId)
            val peer = PairedPeer(
                deviceId = awaitPaired(),
                displayName = hub.name,
                fingerprint = pin,
                lastKnownHost = hub.host,
                lastKnownPort = hub.port,
                pairedAtMs = clock(),
            )
            trustHub(peer, generation)
            peer
        } catch (failure: Throwable) {
            cancel()
            throw failure
        } finally {
            client.close()
        }

        override suspend fun cancel() {
            withContext(NonCancellable) {
                withTimeoutOrNull(3_000) { runCatching { client.cancel(attemptId) } }
            }
            client.close()
        }

        override suspend fun awaitEnd(): String {
            while (true) {
                checkCurrentIdentity()
                val status = client.status(attemptId)
                if (status.state == PairState.ENDED) return status.reason ?: "The pairing ended"
                delay(pairingPollMs)
            }
        }

        private fun checkCurrentIdentity() {
            check(!resetBlocked() && generation == pairingAttemptGeneration.value) { "Identity changed during pairing. Pair again." }
        }

        private suspend fun awaitPaired(): String {
            repeat((PAIRING_ATTEMPT_TTL_MS / pairingPollMs).toInt() + 5) {
                checkCurrentIdentity()
                val status = client.status(attemptId)
                when (status.state) {
                    PairState.PAIRED -> return status.hubDeviceId ?: hub.id ?: error("${hub.name} sent no device id")
                    PairState.ENDED -> error(status.reason ?: "The pairing ended")
                    PairState.PENDING -> delay(pairingPollMs)
                }
            }
            error("The PC did not confirm in time")
        }
    }

    override suspend fun confirmIncomingPairing(attemptId: String): Result<Unit> =
        pairingHost.confirmFromPc(attemptId).toResult()

    override suspend fun rejectIncomingPairing(attemptId: String): Result<Unit> =
        pairingHost.rejectFromPc(attemptId).toResult()

    private suspend fun trustHub(peer: PairedPeer, generation: Long) = autostartMutex.withLock {
        mutex.withLock {
            check(!resetBlocked() && generation == pairingAttemptGeneration.value) { "Identity changed during pairing. Pair again." }
            if (_status.value.role != HomeLanSyncRole.CLIENT) prepareDesktopClientRole()
            invalidateResolution()
            updateSettings {
                it.copy(
                    homeLanSyncEnabled = true,
                    homeLanSyncRole = HomeLanSyncRole.CLIENT,
                    homeLanSyncHub = peer,
                    homeLanSyncRepairNeeded = false,
                    homeLanSyncLastError = null,
                )
            }
            reconcileTrust()
            _status.update {
                it.copy(enabled = true, role = HomeLanSyncRole.CLIENT, lastError = null, lastDetail = "Paired with ${peer.displayName}")
            }
            stopHubLocked()
        }
    }

    private suspend fun trustPeer(peer: PairedPeer) {
        val generation = pairingAttemptGeneration.value
        mutex.withLock {
            check(!resetBlocked() && generation == pairingAttemptGeneration.value) { "Identity changed during pairing. Pair again." }
            updateSettings {
                it.copy(
                    homeLanSyncPeers = it.homeLanSyncPeers.filterNot { known ->
                        known.deviceId == peer.deviceId || known.fingerprint == peer.fingerprint
                    } + peer,
                    homeLanSyncRepairNeeded = false,
                )
            }
            reconcileTrust()
            _status.update { it.copy(lastError = null, lastDetail = "Paired with ${peer.displayName}") }
        }
    }

    override suspend fun removeDevice(deviceId: String) {
        mutex.withLock {
            invalidateResolution()
            updateSettings {
                it.copy(
                    homeLanSyncHub = it.homeLanSyncHub?.takeUnless { hub -> hub.deviceId == deviceId },
                    homeLanSyncPeers = it.homeLanSyncPeers.filterNot { peer -> peer.deviceId == deviceId },
                )
            }
            reconcileTrust()
        }
    }

    private enum class ResetPhase { NOT_STARTED, TRUST_BLOCKED, ROTATED, PRESERVED, RESTORED }

    override suspend fun resetIdentity() {
        var restartGeneration: Long? = null
        var error: Exception? = null
        try {
            identityResetMutex.withLock {
                var wasListening = false
                val resuming = settings().homeLanSyncIdentityResetPending
                var phase = if (resuming) ResetPhase.TRUST_BLOCKED else ResetPhase.NOT_STARTED
                try {
                    mutex.withLock {
                        pairingAttemptGeneration.update { it + 1 }
                        wasListening = hub?.isListening == true
                        stopHubLocked()
                        restartGeneration = hubStopGeneration
                        updateSettings { it.copy(homeLanSyncIdentityResetPending = true) }
                        phase = ResetPhase.TRUST_BLOCKED
                        reconcileTrust()
                    }
                    pairingHost.abandon("This device's identity was reset")
                    try {
                        identity.reset()
                        phase = ResetPhase.ROTATED
                    } catch (failure: Exception) {
                        if (!resuming && (failure as? DeviceIdentityResetException)?.preservedFingerprint != null) {
                            phase = ResetPhase.PRESERVED
                            mutex.withLock {
                                updateSettings { it.copy(homeLanSyncIdentityResetPending = false) }
                                reconcileTrust()
                            }
                            phase = ResetPhase.RESTORED
                        }
                        throw failure
                    }
                    mutex.withLock {
                        updateSettings {
                            it.copy(homeLanSyncHub = null, homeLanSyncPeers = emptyList(),
                                homeLanSyncIdentityResetPending = false, homeLanSyncLastError = null)
                        }
                        reconcileTrust()
                        _status.update { it.copy(lastError = null, lastDetail = "Created a new identity for this device") }
                    }
                } catch (cancelled: CancellationException) {
                    reconcileTrust()
                    if (settings().homeLanSyncIdentityResetPending) _status.update { it.copy(lastError = HOME_LAN_RESET_PENDING) }
                    throw cancelled
                } catch (failure: Exception) {
                    val unchanged = phase == ResetPhase.NOT_STARTED || phase == ResetPhase.RESTORED
                    if (!wasListening || !unchanged) restartGeneration = null
                    val message = if (unchanged) {
                        "Could not reset this device's identity. Existing pairings remain."
                    } else if (phase == ResetPhase.ROTATED) {
                        "A new identity was created, but pairing cleanup could not be saved. $HOME_LAN_RESET_PENDING"
                    } else if (phase == ResetPhase.PRESERVED) {
                        "The original identity remains, but the reset marker could not be cleared. $HOME_LAN_RESET_PENDING"
                    } else {
                        "Could not reset this device's identity. The stored identity could not be verified as unchanged. $HOME_LAN_RESET_PENDING"
                    }
                    reconcileTrust()
                    _status.update { it.copy(lastError = message) }
                    error = IllegalStateException(message, failure)
                }
            }
        } finally {
            reconcileTrust()
        }
        restartGeneration?.let { startHubIfNeeded(it) }
        error?.let { failure ->
            _status.update { it.copy(lastError = failure.message) }
            throw failure
        }
    }

    override suspend fun syncNow(): Result<String> {
        // Never merge into a library that has not finished loading: the merge would be saved
        // over the real file (this wiped Android play history when sync beat startup).
        library.awaitLoaded()
        playlists.awaitLoaded()
        // Hub must be up before the PC acts as its own client (avoids Connection refused).
        if (shouldRunHub()) {
            startHubIfNeeded()
        }
        return mutex.withLock {
            if (resetBlocked()) return@withLock Result.failure(IllegalStateException(HOME_LAN_RESET_PENDING))
            if (!_status.value.enabled) {
                return@withLock Result.failure(IllegalStateException("Home sync is disabled"))
            }
            val target = syncTarget()
            if (target == null) {
                val msg = if (settings().homeLanSyncRepairNeeded) HOME_LAN_REPAIR_NOTICE else "Not paired"
                _status.update { it.copy(lastError = msg) }
                return@withLock Result.failure(IllegalStateException(msg))
            }
            var source = resolutionSource(target)
            val startedAt = clock()
            PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "sync start")
            runCatching {
                val deviceId = ensureDeviceId()
                val (connection, resolved) = openHubClient(target).getOrThrow()
                connection.use { client ->
                    check(rememberHubAddress(source, resolved)) { "Pairing changed during hub discovery" }
                    if (!shouldRunHub(source.role)) source = source.copy(target = target.at(resolved.endpoint))
                    withVaultSyncForeground("Home library sync") {
                        val remoteHearts = client.syncHearts().getOrThrow()
                        library.mergeAndPersistSyncState(remoteHearts)
                        val remotePlaylists = client.syncPlaylists().getOrThrow()
                        playlists.mergeAndPersistSyncState(remotePlaylists)
                        val remotePins = client.syncHomePins().getOrThrow()
                        remotePins?.let { library.mergeAndPersistHomePins(it, livePlaylistIds()) }
                        // What this sync sent and merged. Taken now, not when the slower vault and
                        // rescan steps end, so a heart made meanwhile still goes out on the next resume.
                        val exchangedState = localSyncState()
                        // Null when this side or the peer does not sync cached audio.
                        val plannedAudio = cachedAudio?.let { copies ->
                            val local = cachedAudioDocument(deviceId, library, copies)
                            client.syncCachedAudio(local.forPeer(remoteHearts.spotifyAccountId)).getOrThrow()
                                ?.let { remote -> planCachedAudioTransfers(local, remote, library.favoriteIds.value) }
                        }
                        val rematchedPortable = rematchLocalHearts()
                        val rematchedPlaylistLocals = rematchPlaylistLocals()

                        var vaultDetail = "vault skipped (not configured)"
                        var conflicts = emptyList<VaultConflict>()
                        var plannedVault: List<PendingVaultTransfer>? = null
                        var tombstonesApplied = 0
                        if (vaultStore.isConfigured()) {
                            val heartsOnly = settings().homeLanSyncVaultHeartsOnly
                            val heartedNames = heartedLocalAudioFileNames(library)
                            val result = planVaultTransfers(
                                deviceId = deviceId,
                                store = vaultStore,
                                client = client,
                                heartsOnly = heartsOnly,
                                heartedBasenamesLower = heartedNames,
                            )
                            conflicts = result.conflicts
                            plannedVault = result.pendingTransfers
                            tombstonesApplied = result.tombstonesApplied
                            vaultDetail = "tombs=${result.tombstonesApplied}" +
                                if (heartsOnly) " (hearted only, ${heartedNames.size} names)" else ""
                        }
                        // Sync now copies no files; rescan only when the vault deleted some or the last scan is old.
                        val scannedAt = lastLocalScanAtMs()
                        val rescan = tombstonesApplied > 0 || scannedAt == null || clock() - scannedAt >= localScanFreshMs
                        var rematchedAgain = 0
                        var rematchedPlaylistAgain = 0
                        if (rescan) {
                            refreshLocalLibrary()
                            rematchedAgain = rematchLocalHearts()
                            rematchedPlaylistAgain = rematchPlaylistLocals()
                        }
                        // After the rescan, so files that just arrived get their measurements too.
                        val loudnessDetail = loudness?.let { port -> exchangeLoudness(client, port, deviceId) }
                        val eqDetail = eq?.let { port -> exchangeEq(client, port, deviceId) }
                        val featureDetail = features?.let { port -> exchangeFeatures(client, port, deviceId) }

                        // Unreadable skips offer everything again rather than failing the sync.
                        val kept = try {
                            skips.apply(target.deviceId, plannedVault, plannedAudio)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (err: Exception) {
                            PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "skips not read: ${err.message ?: err}")
                            CopySkips.Planned(plannedVault.orEmpty(), plannedAudio.orEmpty(), emptyList())
                        }
                        val pending = kept.vault
                        val pendingAudio = kept.audio
                        val cachedAudioDetail = when {
                            cachedAudio == null -> null
                            plannedAudio == null -> "cached audio skipped (peer too old)"
                            else -> "cached audio pending ↓${pendingAudio.count { it.direction == VaultCopyDirection.TO_LOCAL }} " +
                                "↑${pendingAudio.count { it.direction == VaultCopyDirection.TO_REMOTE }}"
                        }
                        if (plannedVault != null) {
                            vaultDetail = "vault pending ↓${pending.count { it.direction == VaultCopyDirection.TO_LOCAL }} " +
                                "↑${pending.count { it.direction == VaultCopyDirection.TO_REMOTE }} " + vaultDetail
                        }
                        val skippedCount = kept.skipped.size
                        val rematched = rematchedPortable + rematchedAgain
                        val rematchedPl = rematchedPlaylistLocals + rematchedPlaylistAgain
                        val detail = buildString {
                            append("Hearts (${remoteHearts.ops.size} peer ops)")
                            append("; playlists (${remotePlaylists.playlists.size} peer)")
                            append(remotePins?.let { "; pins (${it.pins.size} peer)" } ?: "; pins skipped (peer too old)")
                            cachedAudioDetail?.let { append("; $it") }
                            loudnessDetail?.let { append("; $it") }
                            eqDetail?.let { append("; $it") }
                            featureDetail?.let { append("; $it") }
                            append("; $vaultDetail")
                            if (rematched > 0) append(", rematched $rematched local hearts")
                            if (rematchedPl > 0) append(", rematched $rematchedPl playlist locals")
                            if (pending.isNotEmpty() || pendingAudio.isNotEmpty()) {
                                append("; confirm ${pending.size + pendingAudio.size} file transfer(s)")
                            }
                            if (skippedCount > 0) append("; $skippedCount skipped")
                            if (!rescan) append("; library scan fresh")
                        }
                        val now = clock()
                        updateSettings {
                            it.copy(
                                homeLanSyncLastAtMs = now,
                                homeLanSyncLastError = null,
                                homeLanSyncLastDetail = detail,
                            )
                        }
                        synchronized(resolutionLock) {
                            check(isCurrent(source) && settings().matches(source)) { PENDING_PLAN_CHANGED }
                            _status.update {
                                it.copy(
                                    lastSyncAtMs = now,
                                    lastError = null,
                                    lastDetail = detail,
                                    vaultProgress = null,
                                    pendingPlan = HomeSyncPlanBinding(
                                        target.deviceId, target.fingerprint, source.role, source.generation,
                                    ),
                                    pendingConflicts = conflicts,
                                    pendingTransfers = pending,
                                    pendingCachedAudio = pendingAudio,
                                    skippedCopies = kept.skipped,
                                    bytesTransferred = 0,
                                    bytesTotal = 0,
                                )
                            }
                            lastSyncMark = SyncMark(now, exchangedState)
                        }
                        detail
                    }
                }
            }.onSuccess {
                PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "sync ok in ${clock() - startedAt} ms")
            }.onFailure { err ->
                if (!isCurrent(source)) return@onFailure
                val message = err.message ?: err.toString()
                PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "sync failed in ${clock() - startedAt} ms: $message")
                updateSettings { it.copy(homeLanSyncLastError = message) }
                _status.update {
                    it.copy(lastError = message, vaultProgress = null)
                }
            }
        }
    }

    /** A failed exchange leaves levelling as it was; the rest of the sync still stands. */
    private suspend fun exchangeLoudness(client: HomeLanSyncClient, port: LoudnessSyncPort, deviceId: String): String =
        client.syncLoudness(port.export(deviceId)).fold(
            onSuccess = { remote -> remote?.let { "loudness: ${port.import(it)} received" } ?: "loudness skipped (peer too old)" },
            onFailure = { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                "loudness failed: ${err.message ?: err}"
            },
        )

    /** A failed exchange leaves every curve as it was; the rest of the sync still stands. */
    private suspend fun exchangeEq(client: HomeLanSyncClient, port: EqSyncPort, deviceId: String): String =
        client.syncEq(port.export(deviceId)).fold(
            onSuccess = { remote -> remote?.let { "EQ: ${port.import(it)} received" } ?: "EQ skipped (peer too old)" },
            onFailure = { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                "EQ failed: ${err.message ?: err}"
            },
        )

    /** A failed exchange leaves every analysis as it was; the rest of the sync still stands. */
    private suspend fun exchangeFeatures(client: HomeLanSyncClient, port: FeatureSyncPort, deviceId: String): String =
        client.syncFeatures(port.export(deviceId)).fold(
            onSuccess = { remote -> remote?.let { "track analysis: ${port.import(it)} received" } ?: "track analysis skipped (peer too old)" },
            onFailure = { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                "track analysis failed: ${err.message ?: err}"
            },
        )

    private suspend fun copyCachedAudio(
        copies: com.universalmusic.player.data.cache.CachedAudioCopies,
        client: HomeLanSyncClient,
        transfer: PendingCachedAudioTransfer,
        onProgress: suspend (detail: String, transferred: Long, total: Long) -> Unit,
    ): CachedAudioTransferOutcome {
        val owner = transfer.offer.ownerCanonicalId
        return executeCachedAudioTransfer(copies, client, transfer, { library.isFavorite(owner) }, onProgress)
    }

    private fun pendingTarget(expected: HomeSyncPlanBinding?): PairedPeer? = synchronized(resolutionLock) {
        val current = settings()
        val binding = _status.value.pendingPlan ?: return@synchronized null
        if (expected != null && binding != expected) return@synchronized null
        current.effectiveTarget()?.takeIf {
            current.homeLanSyncEnabled && binding.generation == resolutionGeneration &&
                binding.matches(it, current.homeLanSyncRole)
        }
    }

    /**
     * Copies the pending vault and cached-audio transfers [only] names (every one when null) over one
     * client. A failed file stays pending and the batch moves on, but
     * [VAULT_BATCH_MAX_CONSECUTIVE_FAILURES] failures in a row stop it (the hub is likely gone) instead
     * of waiting out a timeout per remaining file.
     */
    override suspend fun confirmVaultTransfers(only: Set<PendingCopyKey>?, plan: HomeSyncPlanBinding?): Result<String> = mutex.withLock {
        val target = pendingTarget(plan) ?: return Result.failure(IllegalStateException(PENDING_PLAN_CHANGED))
        val vaultBatch = _status.value.pendingTransfers.filter { only == null || it.key in only }
        val audioBatch = _status.value.pendingCachedAudio.filter { only == null || it.key in only }
        val batchSize = vaultBatch.size + audioBatch.size
        if (batchSize == 0) return Result.success("No pending transfers")
        // copy returns why a file was deliberately not copied, or null once it is there.
        class Item(val name: String, val copy: suspend (HomeLanSyncClient, suspend (String, Long, Long) -> Unit) -> String?,
            val done: (HomeLanSyncStatus) -> HomeLanSyncStatus)
        runCatching {
            if (vaultBatch.isNotEmpty()) require(vaultStore.isConfigured()) { "Vault not configured" }
            val copies = cachedAudio
            if (audioBatch.isNotEmpty()) requireNotNull(copies) { "Cached audio sync is unavailable" }
            val items = vaultBatch.map { transfer ->
                Item(transfer.relPath, { client, progress -> executeVaultTransfer(vaultStore, client, transfer, onProgress = progress); null }) {
                    it.copy(pendingTransfers = it.pendingTransfers.filterNot { t ->
                        t.relPath == transfer.relPath && t.direction == transfer.direction
                    })
                }
            } + audioBatch.map { transfer ->
                Item(transfer.offer.title.ifBlank { transfer.offer.ownerCanonicalId },
                    { client, progress -> copyCachedAudio(copies!!, client, transfer, progress).takeUnless { it.copied }?.message }) {
                    it.copy(pendingCachedAudio = it.pendingCachedAudio - transfer)
                }
            }
            var transferred = 0
            var vaultTransferred = 0
            val failures = mutableListOf<String>()
            val skipNotes = mutableListOf<String>()
            var consecutiveFailures = 0
            withVaultSyncForeground("Vault transfer") {
                clientFactory(target).use { client ->
                    for ((index, item) in items.withIndex()) {
                        if (consecutiveFailures >= VAULT_BATCH_MAX_CONSECUTIVE_FAILURES) break
                        try {
                            val skipNote = item.copy(client) { detail, done, total ->
                                reportVaultProgress("${index + 1}/$batchSize · $detail", done, total)
                            }
                            if (skipNote != null) skipNotes += skipNote else transferred++
                            if (skipNote == null && index < vaultBatch.size) vaultTransferred++
                            consecutiveFailures = 0
                            _status.update(item.done)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (err: Throwable) {
                            consecutiveFailures++
                            failures += "${item.name}: ${err.message ?: err}"
                        }
                    }
                }
            }
            if (vaultTransferred > 0) {
                refreshLocalLibrary()
                rematchLocalHearts()
            }
            val summary = buildString {
                append("Transferred $transferred of $batchSize")
                if (skipNotes.isNotEmpty()) append(", ${skipNotes.size} skipped")
                if (failures.isNotEmpty()) append(", ${failures.size} failed")
                val notTried = batchSize - transferred - skipNotes.size - failures.size
                if (notTried > 0) append(", $notTried not tried")
                skipNotes.firstOrNull()?.let { append(". $it") }
            }
            _status.update {
                it.copy(
                    vaultProgress = null,
                    bytesTransferred = 0,
                    bytesTotal = 0,
                    lastDetail = summary,
                    lastError = failures.firstOrNull()?.let { first -> "Transfer failed: $first" },
                )
            }
            summary
        }.onFailure { err ->
            val message = err.message ?: err.toString()
            _status.update { it.copy(lastError = message, vaultProgress = null) }
        }
    }

    override suspend fun dismissVaultTransfers(only: Set<PendingCopyKey>?, plan: HomeSyncPlanBinding?): Result<String> = mutex.withLock {
        val target = pendingTarget(plan) ?: return Result.failure(IllegalStateException(PENDING_PLAN_CHANGED))
        val vault = _status.value.pendingTransfers.filter { only == null || it.key in only }
        val audio = _status.value.pendingCachedAudio.filter { only == null || it.key in only }
        rememberSkips(target.deviceId, vault, audio)
        val count = vault.size + audio.size
        Result.success("Skipped $count ${if (count == 1) "transfer" else "transfers"}")
    }

    override suspend fun unskipCopy(
        kind: SkippedCopyKind,
        subject: String,
        direction: VaultCopyDirection,
        plan: HomeSyncPlanBinding?,
    ): Result<String> = mutex.withLock {
        val binding = _status.value.pendingPlan
        val target = if (plan == null && binding == null) syncTarget() else pendingTarget(plan)
        if (target == null) return Result.failure(IllegalStateException(PENDING_PLAN_CHANGED))
        runCatching {
            val restored = skips.unskip(target.deviceId, kind, subject, direction, restoreHeld = binding != null)
            _status.update { status ->
                if (status.pendingPlan != binding || syncTarget() != target) return@update status
                status.copy(
                    pendingTransfers = status.pendingTransfers + listOfNotNull(restored.vault),
                    pendingCachedAudio = status.pendingCachedAudio + listOfNotNull(restored.audio),
                    skippedCopies = restored.skipped,
                )
            }
            if (restored.vault != null || restored.audio != null) "Offered again" else "Offered again at the next sync"
        }
    }

    /**
     * Drops [vault] and [audio] from the pending list and remembers them for the peer that offered them.
     */
    private suspend fun rememberSkips(peer: String, vault: List<PendingVaultTransfer>, audio: List<PendingCachedAudioTransfer>) {
        _status.update {
            it.copy(pendingTransfers = it.pendingTransfers - vault.toSet(), pendingCachedAudio = it.pendingCachedAudio - audio.toSet())
        }
        if (vault.isEmpty() && audio.isEmpty()) return
        try {
            val skipped = skips.skip(peer, vault, audio)
            _status.update { it.copy(skippedCopies = skipped) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "skip not saved: ${err.message ?: err}")
            _status.update { it.copy(lastError = "Skip not saved; it may be offered again at the next sync") }
        }
    }

    override suspend fun tombstoneVaultPath(relPath: String): Result<String> = mutex.withLock {
        runCatching {
            val path = relPath.normalizeVaultRelPath()
            require(path.isNotBlank()) { "Blank path" }
            require(vaultStore.isConfigured()) { "Vault not configured" }
            val deviceId = ensureDeviceId()
            val now = clock()
            vaultStore.delete(path)
            val next = mergeTombstones(
                vaultStore.loadTombstones(),
                listOf(VaultTombstone(path, deletedAtMs = now, deviceId = deviceId, revision = now)),
            )
            vaultStore.saveTombstones(next)
            "Tombstoned $path"
        }
    }

    override suspend fun resolveConflictKeepLocal(relPath: String, plan: HomeSyncPlanBinding?): Result<String> = mutex.withLock {
        val path = relPath.normalizeVaultRelPath()
        runCatching {
            val target = pendingTarget(plan) ?: error(PENDING_PLAN_CHANGED)
            require(vaultStore.isConfigured()) { "Vault not configured" }
            check(_status.value.pendingConflicts.any { it.relPath == path }) { "No pending conflict for $path" }
            val size = vaultStore.localSize(path) ?: error("Local file missing for $path")
            val transfer = PendingVaultTransfer(path, VaultCopyDirection.TO_REMOTE, sizeBytes = size)
            withVaultSyncForeground("Vault conflict") {
                clientFactory(target).use { client ->
                    executeVaultTransfer(
                        vaultStore,
                        client,
                        transfer,
                        replaceExisting = true,
                        onProgress = ::reportVaultProgress,
                    )
                }
            }
            resolvedConflict(path, "Kept local $path")
        }.onFailure { err -> conflictFailed(err) }
    }

    override suspend fun resolveConflictKeepRemote(relPath: String, plan: HomeSyncPlanBinding?): Result<String> = mutex.withLock {
        val path = relPath.normalizeVaultRelPath()
        runCatching {
            val target = pendingTarget(plan) ?: error(PENDING_PLAN_CHANGED)
            require(vaultStore.isConfigured()) { "Vault not configured" }
            val conflict = _status.value.pendingConflicts.firstOrNull { it.relPath == path }
                ?: error("No pending conflict for $path")
            val transfer = PendingVaultTransfer(
                relPath = path,
                direction = VaultCopyDirection.TO_LOCAL,
                sizeBytes = conflict.remote.sizeBytes,
                mtimeMs = conflict.remote.mtimeMs,
                contentHash = conflict.remote.contentHash,
            )
            try {
                withVaultSyncForeground("Vault conflict") {
                    clientFactory(target).use { client ->
                        executeVaultTransfer(
                            vaultStore,
                            client,
                            transfer,
                            replaceExisting = true,
                            onProgress = ::reportVaultProgress,
                        )
                    }
                }
            } catch (err: Throwable) {
                // Local copy is untouched (writes are staged); drop the partial remote bytes.
                runCatching { vaultStore.discardStaged(path) }
                throw err
            }
            refreshLocalLibrary()
            resolvedConflict(path, "Kept remote $path")
        }.onFailure { err -> conflictFailed(err) }
    }

    private fun reportVaultProgress(detail: String, transferred: Long, total: Long) {
        _status.update {
            it.copy(vaultProgress = detail, bytesTransferred = transferred, bytesTotal = total)
        }
    }

    /** Drops [path] from pending conflicts only after its copy fully succeeded. */
    private fun resolvedConflict(path: String, detail: String): String {
        _status.update {
            it.copy(
                pendingConflicts = it.pendingConflicts.filterNot { c -> c.relPath == path },
                vaultProgress = null,
                bytesTransferred = 0,
                bytesTotal = 0,
                lastDetail = detail,
            )
        }
        return detail
    }

    /** Failed resolution keeps the conflict pending so the user can retry. */
    private fun conflictFailed(err: Throwable) {
        val message = err.message ?: err.toString()
        _status.update { it.copy(lastError = message, vaultProgress = null) }
    }

    override suspend fun startHubIfNeeded() = startHubIfNeeded(null)

    private suspend fun startHubIfNeeded(expectedStopGeneration: Long?) {
        if (resetBlocked() || !shouldRunHub()) return
        if (!_status.value.enabled) return
        val deviceId = ensureDeviceId()
        mutex.withLock {
            if (expectedStopGeneration != null && (hubStopGeneration != expectedStopGeneration || !scope.isActive)) return
            if (resetBlocked() || !shouldRunHub() || !_status.value.enabled) return
            if (hub?.isListening == true) {
                return
            }
            hub?.stop()
            runCatching {
                val created = hubFactory(
                    HomeLanHubConfig(
                        deviceId = deviceId,
                        port = hubPort,
                        peers = { if (resetBlocked()) emptyList() else settings().homeLanSyncPeers },
                        pairing = pairingHost,
                        onHearts = { remote -> library.mergeAndPersistSyncState(remote) },
                        onPlaylists = { remote -> playlists.mergeAndPersistSyncState(remote) },
                        onHomePins = { remote -> library.mergeAndPersistHomePins(remote, livePlaylistIds()) },
                        onLoudness = loudness?.let { port ->
                            { remote -> port.import(remote); port.export(deviceId) }
                        },
                        onEq = eq?.let { port ->
                            { remote -> port.import(remote); port.export(deviceId) }
                        },
                        onFeatures = features?.let { port ->
                            { remote -> port.import(remote); port.export(deviceId) }
                        },
                        cachedAudio = cachedAudio?.let { CachedAudioHost({ deviceId }, library, it, deviceName) },
                        vault = vaultStore.takeIf { it.isConfigured() },
                        heartedVaultFileNames = {
                            if (settings().homeLanSyncVaultHeartsOnly) heartedLocalAudioFileNames(library) else null
                        },
                        listening = listening,
                    ),
                )
                created.start()
                hub = created
                _status.update {
                    it.copy(hubListening = true, lastError = null, lastDetail = "Hub listening on $hubPort")
                }
                startPairingExpiry()
            }.onFailure { err ->
                hub = null
                _status.update {
                    it.copy(
                        hubListening = false,
                        lastError = err.message ?: "Hub failed to start",
                    )
                }
            }
        }
    }

    override suspend fun stopHub() {
        invalidateResolution()
        mutex.withLock { stopHubLocked() }
    }

    private suspend fun stopHubLocked() {
        invalidateResolution()
        hubStopGeneration++
        pairingExpiryJob?.cancel()
        pairingExpiryJob = null
        hub?.stop()
        hub = null
        _status.update { it.copy(hubListening = false) }
    }

    private class ForegroundResolutionAborted : Exception()

    fun requestListeningDelivery() {
        listeningRunner?.request()
    }

    /** When the store cannot tell, the worker is scheduled anyway and decides from the store itself. */
    suspend fun scheduleListeningDeliveryIfPending() {
        val delivery = listeningDelivery ?: return
        val pending = try {
            delivery.canDeliverPending()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "listening pending check failed: ${err.message ?: err}")
            true
        }
        if (pending) {
            try {
                scheduleListeningDelivery()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "listening scheduling failed: ${err.message ?: err}")
            }
        }
    }

    fun onAppForeground() {
        if (listeningRunner == null) onForegroundListeningCompleted()
        else listeningRunner.request(exchangeOnForeground = true)
        scope.launch {
            var source: ResolutionSource? = null
            runCatching {
                if (!_status.value.enabled) return@runCatching
                startHubIfNeeded()
                if (!shouldRunClient()) return@runCatching
                foregroundSyncHold()?.let { reason ->
                    PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "foreground sync skipped: $reason")
                    return@runCatching
                }
                if (!mutex.tryLock()) return@runCatching
                val captured = try {
                    if (resetBlocked() || !_status.value.enabled || !shouldRunClient()) return@runCatching
                    val target = settings().homeLanSyncHub ?: return@runCatching
                    resolutionSource(target)
                } finally {
                    mutex.unlock()
                }
                source = captured
                val reachable = openHubClient(captured.target) { peer ->
                    if (!mutex.tryLock()) throw ForegroundResolutionAborted()
                    try {
                        if (!isCurrent(captured) || !settings().matches(captured)) throw ForegroundResolutionAborted()
                        clientFactory(peer)
                    } finally {
                        mutex.unlock()
                    }
                }.getOrNull()?.let { (client, resolved) ->
                    client.close()
                    rememberHubAddress(captured, resolved)
                } ?: false
                if (reachable) {
                    syncNow()
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (err is ForegroundResolutionAborted) return@onFailure
                if (source?.let { !isCurrent(it) } == true) return@onFailure
                _status.update {
                    it.copy(lastError = err.message ?: "Home sync foreground check failed")
                }
            }
        }
    }

    /**
     * Why a resume should not sync now, or null when it should: the last sync in this process was
     * under [foregroundSyncIntervalMs] ago and nothing it would send changed here since. Sync now is
     * never held. A process that has not synced yet always syncs on its first resume.
     */
    private fun foregroundSyncHold(): String? {
        val mark = lastSyncMark ?: return null
        val age = clock() - mark.atMs
        if (age < 0 || age >= foregroundSyncIntervalMs) return null
        if (localSyncState() != mark.local) return null
        return "synced ${age / 1_000} s ago, nothing changed here"
    }

    private fun resetBlocked(): Boolean = identityResetMutex.isLocked || settings().homeLanSyncIdentityResetPending

    private fun syncTarget(): PairedPeer? =
        if (resetBlocked()) null else if (shouldRunHub()) localHubTarget(settings().homeLanSyncDeviceId) else settings().homeLanSyncHub

    private fun localHubTarget(deviceId: String?): PairedPeer = PairedPeer(
        deviceId = deviceId.orEmpty(),
        displayName = "This PC",
        fingerprint = identity.fingerprint(),
        lastKnownHost = "127.0.0.1",
        lastKnownPort = hubPort,
        pairedAtMs = 0L,
    )

    private suspend fun openHubClient(
        target: PairedPeer,
        acquireClient: suspend (PairedPeer) -> HomeLanSyncClient = { clientFactory(it) },
    ): Result<Pair<HomeLanSyncClient, ResolveResult.Resolved>> {
        val stored = target.lastKnownHost?.takeIf { it.isNotBlank() }?.let { HubEndpoint(it, target.lastKnownPort) }
        val clients = mutableMapOf<HubEndpoint, HomeLanSyncClient>()
        var trustFailure: String? = null
        val startedAt = clock()
        val resolver = HubEndpointResolver(
            browser = {
                hubBrowser.browse().onEach { advertised ->
                    if (advertised.id == target.deviceId && CertFingerprint.parse(advertised.fp) != target.fingerprint) {
                        trustFailure = HOME_LAN_IDENTITY_CHANGED
                    }
                }
            },
            probe = { endpoint ->
                val client = clients[endpoint] ?: acquireClient(target.at(endpoint)).also { clients[endpoint] = it }
                runCatching {
                    client.probeHub().getOrThrow()
                }.onSuccess {
                    runCatching { clearListeningRefusal(target) }.onFailure { err ->
                        if (err is CancellationException) throw err
                        PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "listening refusal recovery failed: ${err.message ?: err}")
                    }
                }.map { }.onFailure { err ->
                    if (err is CancellationException) throw err
                    trustFailureOf(err)?.let { trustFailure = it }
                }
            },
            log = { PlaybackTrace.log(HOME_SYNC_TRACE_TAG, it) },
        )
        val result = try {
            resolver.resolve(stored, target.fingerprint.hex)
        } catch (err: Throwable) {
            clients.values.forEach { it.close() }
            throw err
        }
        val winner = (result as? ResolveResult.Resolved)?.endpoint
        clients.filterKeys { it != winner }.values.forEach { it.close() }
        return when (result) {
            is ResolveResult.HubNotFound -> {
                trustFailure?.let { PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "$it (${result.reason})") }
                Result.failure(IllegalStateException(trustFailure ?: result.reason))
            }
            is ResolveResult.Resolved -> {
                PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "hub ${result.endpoint} via ${result.via} in ${clock() - startedAt} ms")
                Result.success(clients.getValue(result.endpoint) to result)
            }
        }
    }

    private suspend fun clearListeningRefusal(hub: PairedPeer) {
        val store = listening ?: return
        val current = settings().listeningDeliveryTarget(isDesktop, identity.fingerprint()) ?: return
        val probedPairing = current.copy(hub = hub).pairingIdentity
        if (current.pairingIdentity != probedPairing || store.refusedPairing() != probedPairing) return
        store.setRefusedPairing(null)
        _status.update { if (it.lastError == HOME_LAN_NOT_TRUSTED) it.copy(lastError = null) else it }
    }

    private suspend fun rememberHubAddress(source: ResolutionSource, resolved: ResolveResult.Resolved): Boolean {
        coroutineContext.ensureActive()
        if (!isCurrent(source)) return false
        if (resolved.via != ResolvedVia.MDNS || shouldRunHub(source.role)) return settings().matches(source)
        val endpoint = resolved.endpoint
        val committedSource = source.copy(target = source.target.at(endpoint))
        val resolutionContext = coroutineContext
        var stored = false
        try {
            // Finish an accepted settings commit before cancellation can interrupt its publication.
            withContext(NonCancellable) {
                updateSettings { current ->
                    synchronized(resolutionLock) {
                        if (resolutionContext.isActive && isCurrent(source) && current.matches(source)) {
                            stored = true
                            current.copy(homeLanSyncHub = committedSource.target)
                        } else current
                    }
                }
            }
        } finally {
            reconcileTrust()
        }
        coroutineContext.ensureActive()
        val remembered = synchronized(resolutionLock) {
            stored && isCurrent(committedSource) && settings().matches(committedSource)
        }
        if (!remembered) return false
        PlaybackTrace.log(HOME_SYNC_TRACE_TAG, "resolved hub via mDNS ${endpoint.host}")
        return true
    }

    private fun AppSettings.matches(source: ResolutionSource): Boolean =
        homeLanSyncEnabled && homeLanSyncRole == source.role && effectiveTarget() == source.target

    private fun reconcileTrust() = synchronized(resolutionLock) {
        _trust.value = if (resetBlocked()) HomeLanTrust() else settings().trust()
    }

    private fun AppSettings.effectiveTarget(): PairedPeer? =
        if (homeLanSyncIdentityResetPending || resetBlocked()) null
        else if (shouldRunHub(homeLanSyncRole)) localHubTarget(homeLanSyncDeviceId) else homeLanSyncHub

    /** An attempt that times out disappears from the PC screen without waiting for the next request. */
    private fun startPairingExpiry() {
        pairingExpiryJob?.cancel()
        pairingExpiryJob = scope.launch {
            while (isActive) {
                delay(1_000)
                pairingHost.expireDue()
            }
        }
    }

    private fun shouldRunHub(role: HomeLanSyncRole = _status.value.role): Boolean = when (role) {
        HomeLanSyncRole.HUB -> true
        HomeLanSyncRole.CLIENT -> false
        HomeLanSyncRole.AUTO -> isDesktop
    }

    private fun shouldRunClient(): Boolean = when (_status.value.role) {
        HomeLanSyncRole.CLIENT -> true
        HomeLanSyncRole.HUB -> false
        HomeLanSyncRole.AUTO -> !isDesktop
    }

    private suspend fun ensureDeviceId(): String {
        val existing = settings().homeLanSyncDeviceId
        if (existing != null) return existing
        val id = newDeviceId()
        updateSettings { it.copy(homeLanSyncDeviceId = id) }
        return id
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun newDeviceId(): String =
        "kainos-" + Base64.UrlSafe.encode(secureRandomBytes(12)).trimEnd('=')
}

internal const val HOME_SYNC_TRACE_TAG = "HomeSync"

private fun PairedPeer.at(endpoint: HubEndpoint) = copy(lastKnownHost = endpoint.host, lastKnownPort = endpoint.port)

private fun AppSettings.trust() =
    if (homeLanSyncIdentityResetPending) HomeLanTrust()
    else HomeLanTrust(homeLanSyncHub, homeLanSyncPeers, homeLanSyncRepairNeeded)

private fun PairingReply<Unit>.toResult(): Result<Unit> = when (this) {
    is PairingReply.Ok -> Result.success(Unit)
    is PairingReply.Refused -> Result.failure(IllegalStateException(reason))
}

internal fun trustFailureOf(err: Throwable): String? {
    if ((err as? ResponseException)?.response?.status == HttpStatusCode.Unauthorized) return HOME_LAN_NOT_TRUSTED
    val pinMismatch = generateSequence(err) { it.cause }.any { HUB_PIN_MISMATCH in (it.message ?: "") }
    return if (pinMismatch) HOME_LAN_IDENTITY_CHANGED else null
}

private const val VAULT_BATCH_MAX_CONSECUTIVE_FAILURES = 3
private const val PENDING_PLAN_CHANGED = "The Home sync offers changed. Sync again and review the current offers."

/** A resume within this long of the last sync, with nothing changed here, does not sync again. */
const val FOREGROUND_SYNC_INTERVAL_MS = 10 * 60_000L

/** Sync now rescans the local library only when its last scan is older than this. */
const val LOCAL_SCAN_FRESH_MS = 10 * 60_000L

fun ByteArray.toHex(): String =
    joinToString("") { b -> ((b.toInt() and 0xff) + 0x100).toString(16).substring(1) }
