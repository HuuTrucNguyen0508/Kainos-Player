package com.universalmusic.player.ui.screens

import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.config.AppConfig
import com.universalmusic.player.data.library.HomePinKind
import com.universalmusic.player.data.library.PersistedHomePin
import com.universalmusic.player.data.library.folderPinDisplayName
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.sync.HOME_LAN_SYNC_DEFAULT_PORT
import com.universalmusic.player.data.sync.HomeLanSyncController
import com.universalmusic.player.data.sync.HomeLanSyncRole
import com.universalmusic.player.data.sync.HomeLanTrust
import com.universalmusic.player.data.sync.DiscoveredHub
import com.universalmusic.player.data.sync.PairedPeer
import com.universalmusic.player.data.sync.PairingAttempt
import com.universalmusic.player.data.sync.PairingCode
import com.universalmusic.player.data.sync.HubPairingSession
import com.universalmusic.player.data.sync.parseHubPairingLink
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeoutOrNull
import com.universalmusic.player.data.sync.HomeLanSyncStatus
import com.universalmusic.player.data.sync.PendingCopyKey
import com.universalmusic.player.data.sync.HomeSyncPlanBinding
import com.universalmusic.player.data.sync.SkippedCopy
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.provider.AuthSession
import com.universalmusic.player.platform.SpotifyWebPlaybackState
import com.universalmusic.player.platform.authenticateSpotify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class SettingsPreferencesPresenter(
    val state: StateFlow<AppSettings>,
    private val update: suspend ((AppSettings) -> AppSettings) -> Unit,
    private val scope: CoroutineScope,
    private val pickVault: () -> Unit = {},
    private val clearVault: () -> Unit = {},
    private val hubAutostart: (Boolean) -> Unit = {},
    /** Local tracks with an analysed EQ curve, and all local tracks. */
    val equalizerProgress: StateFlow<Pair<Int, Int>> = MutableStateFlow(0 to 0),
) {
    fun change(transform: (AppSettings) -> AppSettings) {
        scope.launch { update(transform) }
    }

    fun pickVaultFolder() = pickVault()
    fun clearVaultFolder() = clearVault()
    fun setHubAutostart(enabled: Boolean) = hubAutostart(enabled)

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope) =
            SettingsPreferencesPresenter(container.settings, container::updateSettings, scope,
                { container.pickHomeLanVaultFolder() }, { container.setHomeLanVaultFolder(null) },
                { container.setHomeLanHubAutostartEnabled(it) }, container.equalizerProgress)
    }
}

internal data class SettingsFoldersUiState(
    val settings: AppSettings,
    val local: ProviderState,
    val trackCount: Int,
    val message: String?,
    val folders: List<String>,
    val pinnedFolders: Set<String>,
)

internal class SettingsFoldersPresenter(
    settings: StateFlow<AppSettings>,
    local: StateFlow<ProviderState>,
    tracks: StateFlow<List<Track>>,
    message: StateFlow<String?>,
    pins: StateFlow<List<PersistedHomePin>>,
    private val folders: () -> List<String>,
    private val refreshLibrary: () -> Unit,
    private val pickFolder: () -> Unit,
    private val removeFolder: (String) -> Unit,
    private val includeMediaStore: (Boolean) -> Unit,
    private val pinFolder: (String, Boolean) -> Unit,
    scope: CoroutineScope,
) {
    val state: StateFlow<SettingsFoldersUiState> = combine(settings, local, tracks, message, pins) {
            config, provider, catalog, notice, homePins ->
        derive(config, provider, catalog, notice, homePins)
    }.stateIn(scope, SharingStarted.Eagerly, derive(settings.value, local.value, tracks.value, message.value, pins.value))

    private fun derive(settings: AppSettings, local: ProviderState, tracks: List<Track>, message: String?, pins: List<PersistedHomePin>) =
        SettingsFoldersUiState(settings, local, tracks.size, message, folders(),
            pins.filter { it.kind == HomePinKind.LOCAL_FOLDER }.map { it.targetId }.toSet())

    fun refresh() = refreshLibrary()
    fun addFolder() = pickFolder()
    fun remove(folder: String) = removeFolder(folder)
    fun setMediaStore(enabled: Boolean) = includeMediaStore(enabled)
    fun togglePin(folder: String) = pinFolder(folder, folder !in state.value.pinnedFolders)

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope) = SettingsFoldersPresenter(
            container.settings, container.local.state, container.local.libraryTracks,
            container.localLibraryMessage, container.library.homePins, container::effectiveLocalMusicFolders,
            container::refreshLocalLibrary, { container.addLocalMusicFolderFromPicker() },
            { container.removeLocalMusicFolder(it) }, { container.setIncludeMediaStoreLibrary(it) },
            { folder, pinned ->
                if (pinned) container.library.pinHome(HomePinKind.LOCAL_FOLDER, folder, folderPinDisplayName(folder), "Local folder")
                else container.library.unpinHome(HomePinKind.LOCAL_FOLDER, folder)
            }, scope,
        )
    }
}

internal data class SettingsConnectUiState(
    val settings: AppSettings,
    val config: AppConfig,
    val ready: Boolean,
    val spotify: ProviderState,
    val youtube: ProviderState,
    val playback: SpotifyWebPlaybackState,
    val libraryLoading: Boolean,
    val libraryError: String?,
    val action: ProviderActionState,
)

internal data class ProviderActionState(
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    /** Where the action was started, which is where its result belongs. Null for the connected-account tools. */
    val spot: SettingsTarget? = null,
)

internal class SettingsConnectPresenter(
    private val settings: StateFlow<AppSettings>,
    private val ready: StateFlow<Boolean>,
    private val spotify: StateFlow<ProviderState>,
    private val youtube: StateFlow<ProviderState>,
    private val playback: StateFlow<SpotifyWebPlaybackState>,
    private val libraryLoading: StateFlow<Boolean>,
    private val libraryError: StateFlow<String?>,
    private val config: () -> AppConfig,
    val nativeSpotify: Boolean,
    private val updateSettings: suspend ((AppSettings) -> AppSettings) -> Unit,
    private val beginLogin: suspend () -> AuthSession,
    private val completeLogin: suspend (String) -> Unit,
    private val disconnectAccount: suspend () -> Unit,
    private val prepareReceiver: suspend () -> Boolean,
    private val refresh: suspend () -> Unit,
    private val scope: CoroutineScope,
) {
    private val action = MutableStateFlow(ProviderActionState())
    private fun base() = SettingsConnectUiState(settings.value, config(), ready.value, spotify.value,
        youtube.value, playback.value, libraryLoading.value, libraryError.value, action.value)
    val state: StateFlow<SettingsConnectUiState> = combine(
        combine(settings, ready, spotify, youtube, playback) { prefs, loaded, sp, yt, player ->
            SettingsConnectUiState(prefs, config(), loaded, sp, yt, player, false, null, action.value)
        },
        libraryLoading, libraryError, action,
    ) { base, loading, error, operation -> base.copy(libraryLoading = loading, libraryError = error, action = operation) }
        .stateIn(scope, SharingStarted.Eagerly, base())

    private fun perform(spot: SettingsTarget? = null, operation: suspend () -> String?) {
        if (action.value.busy || !ready.value) return
        action.update { it.copy(busy = true, error = null, notice = null, spot = spot) }
        scope.launch {
            try {
                val notice = operation()
                action.update { it.copy(notice = notice) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                action.update { it.copy(error = failure.message ?: "Provider connection failed. Try again.") }
            } finally {
                action.update { it.copy(busy = false) }
            }
        }
    }

    fun saveSpotifyClientId(clientId: String) = perform(SettingsTarget.SpotifyClientId) {
        updateSettings { it.copy(spotifyClientId = clientId.trim().takeIf(String::isNotBlank)) }
        "Client ID saved."
    }

    fun saveYouTubeKey(apiKey: String) = perform(SettingsTarget.YouTubeKey) {
        updateSettings { it.copy(youtubeDataApiKey = apiKey.trim().takeIf(String::isNotBlank)) }
        "API key saved."
    }

    fun connect() = perform(SettingsTarget.SpotifySignIn) {
        val login = beginLogin()
        val redirect = authenticateSpotify(login.authorizationUrl, login.redirectScheme)
        if (redirect == null) "Finish signing in in your browser to connect Spotify."
        else {
            completeLogin(redirect)
            if (spotify.value == ProviderState.RATE_LIMITED)
                "Spotify connected, but the developer API quota is exhausted. Playback may work; library refresh should wait."
            else { refresh(); "Spotify connected." }
        }
    }

    fun disconnect() = perform(SettingsTarget.SpotifySignIn) { disconnectAccount(); null }
    fun setupReceiver() = perform(SettingsTarget.SpotifyPlayback) {
        check(prepareReceiver()) {
            (playback.value as? SpotifyWebPlaybackState.Failed)?.reason?.let(::spotifyPlaybackFailureMessage)
                ?: "Spotify receiver setup failed. Try setup again."
        }
        "Receiver started. Complete Spotify sign-in if a browser page opens, then choose a track in Kainos."
    }

    fun saveDiscoverWeekly(link: String) = perform {
        updateSettings { it.copy(spotifyDiscoverWeeklyPlaylistId = link.trim().ifEmpty { null }) }
        refresh()
        "Saved Discover Weekly link and refreshed."
    }

    fun refreshLibrary() = perform { refresh(); null }

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope) = SettingsConnectPresenter(
            container.settings, container.ready, container.spotify.state, container.youtube.state,
            container.spotifyWebPlayback.state, container.spotifyLibraryLoading, container.spotifyLibraryError,
            { container.config }, !container.spotifyWebPlayback.requiresStreamingScope, container::updateSettings,
            container.spotify::beginLogin, container.spotify::completeLogin, container::disconnectSpotify,
            { container.spotifyWebPlayback.prepareAuthentication() != null }, container::refreshSpotifyLibrary, scope,
        )
    }
}

internal sealed interface PairingUiState {
    data object Idle : PairingUiState
    data object Searching : PairingUiState
    /** [scanned] marks a hub read from the PC's QR code rather than found on the network. */
    data class Found(val hubs: List<DiscoveredHub>, val scanned: Boolean = false) : PairingUiState
    data class Confirming(val attemptId: String, val hub: DiscoveredHub, val code: PairingCode) : PairingUiState
    data class WaitingForPc(val attemptId: String, val hub: DiscoveredHub, val code: PairingCode) : PairingUiState
    data class Paired(val peer: PairedPeer) : PairingUiState
    data class Failed(val reason: String) : PairingUiState
}

internal data class SettingsSyncUiState(
    val status: HomeLanSyncStatus,
    val trust: HomeLanTrust,
    val incoming: PairingAttempt? = null,
    val pairing: PairingUiState = PairingUiState.Idle,
    val busy: Boolean = false,
    val notice: String? = null,
)

internal class SettingsSyncPresenter(
    private val controller: HomeLanSyncController,
    private val scope: CoroutineScope,
    private val discoveryTimeoutMs: Long = 10_000,
    private val pairingLinkRefreshMs: Long = 10_000,
) {
    private val operation = MutableStateFlow(false to (null as String?))
    private val pairing = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
    private var pairingJob: Job? = null
    private var session: HubPairingSession? = null
    private var confirmation: CompletableDeferred<Unit>? = null
    val state: StateFlow<SettingsSyncUiState> = combine(
        controller.status, controller.trust, controller.incomingPairing, pairing, operation,
    ) { status, trust, incoming, pairing, op ->
        SettingsSyncUiState(status, trust, incoming, pairing, op.first, op.second)
    }.stateIn(scope, SharingStarted.Eagerly,
        SettingsSyncUiState(controller.status.value, controller.trust.value, controller.incomingPairing.value))

    /**
     * The QR code this PC shows while its hub listens; null on a phone. Read again every
     * [pairingLinkRefreshMs] while shown, so a new Wi-Fi address reaches the code.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pairingLink: StateFlow<String?> = controller.status.map { it.hubListening }.distinctUntilChanged()
        .flatMapLatest { listening ->
            if (!listening) flowOf<String?>(null) else flow {
                while (true) {
                    emit(controller.pairingLink())
                    delay(pairingLinkRefreshMs)
                }
            }
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(), null)

    fun setNotice(message: String) { operation.value = operation.value.first to message }

    private fun run(operation: suspend () -> String) {
        if (this.operation.value.first) return
        this.operation.value = true to null
        scope.launch {
            try { setNotice(operation()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) { setNotice(failure.message ?: "Home sync failed. Try again.") }
            finally { this@SettingsSyncPresenter.operation.value = false to this@SettingsSyncPresenter.operation.value.second }
        }
    }

    fun search() {
        if (pairingJob?.isActive == true || session != null) return
        pairing.value = PairingUiState.Searching
        pairingJob = scope.launch {
            try {
                val hubs = linkedMapOf<String, DiscoveredHub>()
                withTimeoutOrNull(discoveryTimeoutMs) {
                    controller.discoverHubs().collect { hub ->
                        hubs[hub.fp] = hub
                        pairing.value = PairingUiState.Found(hubs.values.toList())
                    }
                }
                if (hubs.isEmpty()) pairing.value = PairingUiState.Failed("No PCs found. Open Kainos on your PC and enable home sync on the same Wi-Fi.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) { pairing.value = PairingUiState.Failed(failure.message ?: "Could not find a PC. Try again.") }
        }
    }

    /** Lists the PC a scanned code names; pairing starts only when the user taps it, then both screens compare codes. */
    fun scanned(raw: String) {
        if (session != null) return
        pairingJob?.cancel()
        pairing.value = parseHubPairingLink(raw).fold(
            onSuccess = { PairingUiState.Found(listOf(it), scanned = true) },
            onFailure = { PairingUiState.Failed(it.message ?: "This is not a Kainos pairing code.") },
        )
    }

    /** A pairing link read from the clipboard goes the same way as a scanned code. */
    fun pasted(raw: String?) {
        if (session != null) return
        if (raw.isNullOrBlank()) {
            pairingJob?.cancel()
            pairing.value = PairingUiState.Failed("The clipboard is empty. Copy the hub's pairing link, then tap Paste pairing link.")
        } else scanned(raw)
    }

    /** The camera could not scan, for example because the permission was refused. */
    fun scanUnavailable(reason: String) {
        if (session == null) pairing.value = PairingUiState.Failed(reason)
    }

    fun pair(hub: DiscoveredHub) {
        if (session != null || pairing.value !is PairingUiState.Found) return
        val discovery = pairingJob
        pairing.value = PairingUiState.Searching
        pairingJob = scope.launch {
            discovery?.cancelAndJoin()
            var paired = false
            try {
                val started = controller.pairWith(hub)
                session = started
                val confirmed = CompletableDeferred<Unit>()
                confirmation = confirmed
                pairing.value = PairingUiState.Confirming(started.attemptId, started.hub, started.code)
                coroutineScope {
                    val ended = async { started.awaitEnd() }
                    select {
                        confirmed.onAwait { }
                        ended.onAwait { reason -> error(reason) }
                    }
                    ended.cancelAndJoin()
                }
                pairing.value = PairingUiState.WaitingForPc(started.attemptId, started.hub, started.code)
                val peer = started.confirm()
                paired = true
                pairing.value = PairingUiState.Paired(peer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                pairing.value = PairingUiState.Failed(failure.message ?: "Pairing failed. Try again.")
            } finally {
                confirmation = null
                val current = session
                session = null
                if (!paired) withContext(NonCancellable) { current?.cancel() }
            }
        }
    }

    fun confirm() {
        if (pairing.value is PairingUiState.Confirming) confirmation?.complete(Unit)
    }

    fun cancelPairing() {
        pairing.value = PairingUiState.Failed("Pairing cancelled. Start again when you are ready.")
        pairingJob?.cancel()
    }

    fun dispose() {
        pairingJob?.cancel()
        pairing.value = PairingUiState.Idle
    }

    fun enable(enabled: Boolean) = run { controller.enable(enabled); "Home sync ${if (enabled) "enabled" else "disabled"}." }

    /** Desktop: whether this PC runs the hub or pairs with another one, like a phone. */
    fun setRole(role: HomeLanSyncRole) {
        val current = controller.status.value.role
        if (role == current || (role == HomeLanSyncRole.HUB && current == HomeLanSyncRole.AUTO)) return
        run {
            pairingJob?.cancelAndJoin()
            pairing.value = PairingUiState.Idle
            controller.setRole(role)
            if (role == HomeLanSyncRole.CLIENT) {
                "This PC no longer runs a hub. Pair it with your hub to sync."
            } else {
                "This PC is the hub again. Pair your phone with it."
            }
        }
    }
    fun confirmIncoming(attemptId: String) = run { controller.confirmIncomingPairing(attemptId).getOrThrow(); "Confirmed. Waiting for the phone." }
    fun rejectIncoming(attemptId: String) = run { controller.rejectIncomingPairing(attemptId).getOrThrow(); "Pairing rejected." }
    fun removeDevice(deviceId: String) = run {
        controller.removeDevice(deviceId)
        if ((pairing.value as? PairingUiState.Paired)?.peer?.deviceId == deviceId) pairing.value = PairingUiState.Idle
        "Device removed."
    }
    fun resetIdentity() = run {
        pairingJob?.cancelAndJoin()
        controller.resetIdentity()
        pairing.value = PairingUiState.Idle
        "Identity reset. Pair your devices again."
    }
    fun syncNow() = run { controller.syncNow().getOrThrow() }
    /** Copies ([confirm]) or skips the pending copies [only] names, or every pending one when null. */
    fun transferCopies(only: Set<PendingCopyKey>?, confirm: Boolean, plan: HomeSyncPlanBinding?) = run {
        (if (confirm) controller.confirmVaultTransfers(only, plan) else controller.dismissVaultTransfers(only, plan)).getOrThrow()
    }
    fun unskip(copies: List<SkippedCopy>, plan: HomeSyncPlanBinding?) = run {
        val offered = copies.map { controller.unskipCopy(it.kind, it.subject, it.direction, plan).getOrThrow() }
        offered.singleOrNull() ?: "Un-skipped ${copies.size} copies"
    }
    /** Keeps this device's copy ([keepLocal]) or the other device's for each conflicting path, one after another. */
    fun resolve(paths: Set<String>, keepLocal: Boolean, plan: HomeSyncPlanBinding? = null) = run {
        val failures = paths.mapNotNull { path ->
            (if (keepLocal) controller.resolveConflictKeepLocal(path, plan) else controller.resolveConflictKeepRemote(path, plan))
                .exceptionOrNull()?.let { "$path: ${it.message ?: it}" }
        }
        val side = if (keepLocal) "local" else "remote"
        when {
            failures.isEmpty() && paths.size == 1 -> "Kept $side ${paths.single()}"
            failures.isEmpty() -> "Kept $side for ${paths.size} files"
            failures.size == paths.size && paths.size == 1 -> error(failures.single())
            else -> "Kept $side for ${paths.size - failures.size} of ${paths.size}; failed ${failures.first()}"
        }
    }
    fun removeVaultFile(path: String) = run { controller.tombstoneVaultPath(path.trim()).getOrThrow() }

    companion object {
        fun from(container: AppContainer, scope: CoroutineScope) = SettingsSyncPresenter(container.homeLanSync, scope)
    }
}
