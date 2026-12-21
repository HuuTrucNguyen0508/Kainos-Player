package com.universalmusic.player.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.data.sync.HUB_OWNED_BY_ANOTHER_INSTANCE
import com.universalmusic.player.data.sync.HeadlessPairingAction
import com.universalmusic.player.data.sync.HeadlessPairingApprover
import com.universalmusic.player.data.sync.HomeLanSyncRole
import com.universalmusic.player.data.sync.pairingRequestDir
import com.universalmusic.player.data.sync.requestHeadlessPairing
import com.universalmusic.player.data.sync.HubOwnership
import com.universalmusic.player.data.sync.HubProcessMode
import com.universalmusic.player.data.sync.hubOnlyExitStatus
import com.universalmusic.player.data.sync.awaitHubOnlyClientRole
import com.universalmusic.player.platform.desktopHubOwnership
import com.universalmusic.player.app.UiRequest
import com.universalmusic.player.app.ensureAppContainer
import com.universalmusic.player.platform.DesktopIsolation
import com.universalmusic.player.platform.installCrashLogging
import com.universalmusic.player.platform.mprisBusName
import com.universalmusic.player.platform.unbindPlatformMediaControls
import com.universalmusic.player.ui.UniversalMusicApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess
import io.ktor.client.HttpClient
import java.util.concurrent.CompletableFuture
import com.universalmusic.player.platform.createHttpClient

fun main(args: Array<String>) {
    installCrashLogging()
    com.universalmusic.player.platform.PlaybackTrace.debugEnabled = System.getenv("KAINOS_TRACE_DEBUG") == "1"
    if (args.firstOrNull() == "--perf-storage") {
        require(DesktopIsolation.current.isIsolated)
        runStorageProbe()
        return
    }
    if (args.firstOrNull() == "--perf-playback") {
        require(DesktopIsolation.current.isIsolated) { "Performance runs require an isolated instance" }
        runPlaybackProbe(args.drop(1))
        return
    }

    val isolation = try {
        DesktopIsolation.current
    } catch (e: IllegalArgumentException) {
        com.universalmusic.player.platform.PlaybackTrace.log("Warning", "kainos-player: ${e.message}")
        exitProcess(2)
    }
    runPairingCommand(args, isolation.dataDir)?.let { status -> exitProcess(status) }
    println("Kainos data dir ${isolation.dataDir}, hub port ${isolation.hubPort}, MPRIS ${mprisBusName(isolation.instance)}")
    val guiLock = if (args.none { it == "--hub-only" }) {
        com.universalmusic.player.platform.GuiInstanceLock.acquire(isolation.dataDir) ?: run {
            System.err.println("kainos-player: another GUI is already using ${isolation.dataDir}. Close it before opening another window.")
            exitProcess(75)
        }
    } else null
    val serialHttp = java.lang.Boolean.getBoolean("kainos.perf.serialHttp")
    if (serialHttp) require(isolation.isIsolated) { "Serial HTTP diagnostic requires isolation" }
    // Overlap client initialization with GUI startup; AppContainer receives this same client.
    val httpClient = if (args.none { it == "--hub-only" } && !serialHttp) {
        CompletableFuture.supplyAsync { createHttpClient() }
    } else null
    val ownership = desktopHubOwnership(hubOnly = args.any { it == "--hub-only" })
    val mode = ownership.mode
    val container = AtomicReference<AppContainer?>()
    val closeMonitor = Any()
    fun closeHub() = synchronized(closeMonitor) {
        runBlocking { ownership.close { container.get()?.homeLanSync?.stopHub() } }
    }
    val shutdown = Thread({ closeHub() }, "kainos-hub-shutdown")
    Runtime.getRuntime().addShutdownHook(shutdown)
    val exitCode = try {
        val acquired = runBlocking { ownership.acquire() }
        if (!acquired) System.err.println(HUB_OWNED_BY_ANOTHER_INSTANCE)
        if (!acquired && mode != HubProcessMode.GUI) {
            hubOnlyExitStatus(ownerLockAcquired = false)
        } else if (mode != HubProcessMode.GUI) {
            runHubOnly(ensureAppContainer(hubOnly = true).also(container::set), ownership)
        } else {
            runGui(container::set, httpClient, ownership)
            0
        }
    } finally {
        try { closeHub() } finally { Runtime.getRuntime().removeShutdownHook(shutdown); guiLock?.close() }
    }
    if (exitCode != 0) exitProcess(exitCode)
}

private fun runGui(
    onContainer: (AppContainer) -> Unit,
    httpClient: CompletableFuture<HttpClient>?,
    ownership: HubOwnership,
) {
    val icon = BitmapPainter(useResource("icon.png", ::loadImageBitmap))
    application {
        if (System.getenv("KAINOS_PERF_MARKERS") == "1") println("PERF\tcontainer_begin\t${System.nanoTime()}")
        val container = ensureAppContainer(
            httpClient = httpClient?.join(),
            requireLocalHubOwnership = ownership::requireGuiOwnershipForClientRole,
        ) { name ->
            if (System.getenv("KAINOS_PERF_MARKERS") == "1") println("PERF\t$name\t${System.nanoTime()}")
        }.also(onContainer)
        if (System.getenv("KAINOS_PERF_MARKERS") == "1") println("PERF\tcontainer_end\t${System.nanoTime()}")
        val firstDraw = androidx.compose.runtime.remember { AtomicBoolean(false) }
        LaunchedEffect(container) {
            container.enableListeningHandoff()
            container.enableGuiPlayer()
            if (System.getenv("KAINOS_PERF_LIBRARY") == "1") {
                require(DesktopIsolation.current.isIsolated)
                container.ready.first { it }
                while (!firstDraw.get()) withFrameNanos { }
                container.typeAheadLibrarySearch("probe")
                kotlinx.coroutines.withTimeout(10_000) {
                    container.libraryTypeAhead.first { it.isEmpty() }
                    container.textInputFocused.first { it }
                }
                withFrameNanos { }
                withFrameNanos { }
                println("PERF\tlibrary_interactive\t${System.nanoTime()}")
            }
            if (System.getenv("KAINOS_PERF_IDLE_QUEUE") == "1") {
                require(DesktopIsolation.current.isIsolated)
                container.ready.first { it }
                val items = List(512) { i ->
                    com.universalmusic.player.data.session.PersistedQueueItem("probe:$i",
                        com.universalmusic.player.data.library.PersistedTrack("probe:$i", "Probe $i", durationMs = 2_000))
                }
                container.player.restorePaused(com.universalmusic.player.data.session.SessionSnapshot(items = items))
                delay(2_000)
                check(container.player.queueState.value.items.size == 512)
                println("PERF\tidle_begin\t${System.nanoTime()}")
                delay(5_000)
                println("PERF\tidle_end\t${System.nanoTime()}")
            }
        }
        LaunchedEffect(container, firstDraw) {
            while (!firstDraw.get()) withFrameNanos { }
            delay(1_000)
            if (container.settings.value.gapless && !java.lang.Boolean.getBoolean("kainos.perf.noMpvWarmup")) {
                com.universalmusic.player.platform.DesktopPlaybackWarmup.start()
            }
        }
        val state = rememberWindowState(width = 1280.dp, height = 800.dp)
        Window(
            onCloseRequest = {
                unbindPlatformMediaControls()
                com.universalmusic.player.platform.DesktopPlaybackWarmup.close()
                // Bounded so a wedged disk never blocks quitting.
                runBlocking { withTimeoutOrNull(2_000) { container.flushListeningSession() } }
                exitApplication()
            },
            title = "Kainos Player",
            state = state,
            icon = icon,
            // Preview so Space is not delivered to the last-focused Button / list row.
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                if (container.textInputFocused.value) return@Window false
                when {
                    event.key == Key.Spacebar -> {
                        container.player.togglePlayPause()
                        true
                    }
                    event.isCtrlPressed && (event.key == Key.F || event.key == Key.K) -> {
                        container.requestUi(UiRequest.FOCUS_SEARCH)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.Q -> {
                        container.requestUi(UiRequest.TOGGLE_QUEUE)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionRight -> {
                        container.player.skipToNext()
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionLeft -> {
                        container.player.skipToPrevious()
                        true
                    }
                    else -> {
                        // Type-to-search: a printable key with nothing focused starts a Library search.
                        val typed = event.typedText() ?: return@Window false
                        container.typeAheadLibrarySearch(typed)
                        true
                    }
                }
            },
            onKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                if (event.key == Key.Escape) {
                    container.requestUi(UiRequest.DISMISS_OVERLAY)
                    return@Window true
                }
                false
            },
        ) {
            // Focus is the desktop's resume: a PC that syncs through another hub syncs then (throttled).
            val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(container, focused) { if (focused) container.onDesktopWindowFocused() }
            Box(Modifier.fillMaxSize().drawWithContent {
                drawContent()
                if (firstDraw.compareAndSet(false, true) && System.getenv("KAINOS_PERF_MARKERS") == "1") {
                    println("PERF\tfirst_draw\t${System.nanoTime()}")
                }
            }) { UniversalMusicApp(container) }
        }
    }
}

/** The character a plain keystroke types, or null for modifiers, shortcuts, controls and Space. */
private fun KeyEvent.typedText(): String? {
    if (isCtrlPressed || isAltPressed || isMetaPressed) return null
    val codePoint = utf16CodePoint
    if (codePoint <= 0 || codePoint == CHAR_UNDEFINED) return null
    if (Character.isISOControl(codePoint) || Character.isWhitespace(codePoint)) return null
    if (!Character.isDefined(codePoint)) return null
    return String(Character.toChars(codePoint))
}

private const val CHAR_UNDEFINED = 0xFFFF

private fun runHubOnly(
    container: AppContainer,
    ownership: HubOwnership,
): Int = runBlocking {
    while (!container.ready.value) {
        delay(50)
    }
    if (ownership.handoffUnmanagedHub { container.homeLanSync.stopHub() }) return@runBlocking 0
    val settings = container.settings.value
    if (!settings.homeLanSyncEnabled) {
        System.err.println("kainos-player --hub-only: home sync disabled; exiting")
        return@runBlocking 0
    }
    // Exits 0, so a login unit left enabled does not restart it in a loop.
    if (settings.homeLanSyncRole == HomeLanSyncRole.CLIENT) {
        System.err.println("kainos-player --hub-only: this device syncs through another hub " +
            "(Settings → Devices and sync), so it runs no hub; exiting")
        return@runBlocking 0
    }
    container.homeLanSync.startHubIfNeeded()
    if (!container.homeLanSync.status.value.hubListening) {
        val status = hubOnlyExitStatus(ownerLockAcquired = true)
        val outcome = "exiting"
        System.err.println("Kainos home sync hub failed to listen: ${container.homeLanSync.status.value.lastError}; $outcome")
        return@runBlocking status
    }
    println("Kainos home sync hub listening")
    container.homeLanSync.pairingLink()?.let { println("Kainos pairing link: $it") }
        ?: println("Kainos pairing link unavailable: no home-network address (set KAINOS_HUB_ADVERTISE_HOST)")
    val approver = HeadlessPairingApprover(
        controller = container.homeLanSync,
        dir = pairingRequestDir(DesktopIsolation.current.dataDir),
        log = { println("Kainos pairing: $it") },
    )
    val approval = launch {
        try {
            approver.run()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            System.err.println("Kainos headless pairing disabled: ${error.message ?: error}")
        }
    }
    try {
        awaitHubOnlyClientRole {
            val current = container.settings.value.homeLanSyncRole
            if (current == HomeLanSyncRole.CLIENT) current else container.settingsStore.read().homeLanSyncRole
        }
        System.err.println("kainos-player --hub-only: role changed to CLIENT; stopping the hub")
        0
    } finally {
        approval.cancel()
    }
}

/**
 * `--pair-confirm <attempt-id> <code>`, `--pair-reject <attempt-id>` and `--pair-link` answer the running `--hub-only`
 * process through the data dir; null when [args] name none of them.
 */
private fun runPairingCommand(args: Array<String>, dataDir: java.nio.file.Path): Int? {
    val index = args.indexOfFirst { it in PAIRING_COMMANDS }
    if (index < 0) return null
    val action = when (args[index]) {
        "--pair-confirm" -> HeadlessPairingAction.CONFIRM
        "--pair-reject" -> HeadlessPairingAction.REJECT
        else -> HeadlessPairingAction.LINK
    }
    val attemptId = if (action != HeadlessPairingAction.LINK) args.getOrNull(index + 1) else null
    val code = if (action == HeadlessPairingAction.CONFIRM) args.getOrNull(index + 2) else null
    val (status, message) = try {
        requestHeadlessPairing(pairingRequestDir(dataDir), action, attemptId, code)
    } catch (error: Exception) {
        1 to "kainos-player: pairing request failed: ${error.message ?: error}"
    }
    (if (status == 0) System.out else System.err).println(message)
    return status
}

private val PAIRING_COMMANDS = setOf("--pair-confirm", "--pair-reject", "--pair-link")
