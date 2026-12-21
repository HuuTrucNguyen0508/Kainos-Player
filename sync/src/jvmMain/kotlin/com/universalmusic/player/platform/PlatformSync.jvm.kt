package com.universalmusic.player.platform

import com.universalmusic.player.data.sync.HubOwnership
import com.universalmusic.player.data.sync.HubProcessMode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

private val hubUserService by lazy { HubUserService.current() }

private var processHubOwnership: HubOwnership? = null

fun desktopHubOwnership(hubOnly: Boolean): HubOwnership {
    val mode = hubUserService.processMode(hubOnly, System.getenv("KAINOS_HUB_UNIT"))
    check(processHubOwnership == null)
    return HubOwnership(DesktopIsolation.current, hubUserService, mode).also { processHubOwnership = it }
}

actual fun createHomeLanSyncHub(config: HomeLanHubConfig): com.universalmusic.player.data.sync.HomeLanSyncHub {
    val identity = jvmPlatformDeviceIdentity()
    val hub = com.universalmusic.player.data.sync.DesktopHomeLanSyncHub(config, identity.material())
    val advertiser = com.universalmusic.player.data.sync.AvahiHubAdvertiser(
        port = config.port,
        certSha256Hex = identity.fingerprint().hex,
        deviceId = config.deviceId,
        instanceLabel = DesktopIsolation.current.instance,
    )
    return AdvertisedHub(hub, advertiser)
}

private class AdvertisedHub(
    private val hub: com.universalmusic.player.data.sync.HomeLanSyncHub,
    private val advertiser: com.universalmusic.player.data.sync.AvahiHubAdvertiser,
) : com.universalmusic.player.data.sync.HomeLanSyncHub by hub {
    override suspend fun start() {
        val owner = checkNotNull(processHubOwnership) { "Desktop hub ownership was not initialized" }
        owner.startHub {
            try {
                hub.start()
                advertiser.start()
            } catch (error: Throwable) {
                advertiser.stop()
                hub.stop()
                throw error
            }
        }
    }

    override suspend fun stop() {
        advertiser.stop()
        hub.stop()
    }
}

actual fun createHomeLanVaultStore(
    vaultRootProvider: () -> String?,
): com.universalmusic.player.data.sync.HomeLanVaultStore =
    com.universalmusic.player.data.sync.JvmHomeLanVaultStore(
        vaultRootProvider = vaultRootProvider,
        statePath = homeLanConfigDir().resolve("vault-sync-state.json"),
    )

actual fun homeLanHubPort(): Int = DesktopIsolation.current.hubPort

actual fun homeLanDeviceName(): String =
    runCatching { java.io.File("/etc/hostname").readText().trim() }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: "Linux PC"

actual fun homeLanPairingAddress(): String? =
    hubAdvertiseHost(System.getenv(HUB_ADVERTISE_HOST_VAR)) ?: currentLanAddress()?.ipv4

/** Names the host a hub's pairing link carries, such as its Tailscale address; mDNS is unchanged. */
const val HUB_ADVERTISE_HOST_VAR = "KAINOS_HUB_ADVERTISE_HOST"

private val warnedAdvertiseHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/**
 * The [HUB_ADVERTISE_HOST_VAR] override, or null when unset. A value a phone would refuse (a name,
 * a public address) is ignored with one warning, so the link falls back to the LAN address.
 */
internal fun hubAdvertiseHost(raw: String?): String? {
    val host = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (com.universalmusic.player.data.sync.isPairableHubHost(host)) return host
    if (warnedAdvertiseHosts.add(host)) {
        PlaybackTrace.log("Warning", "$HUB_ADVERTISE_HOST_VAR=$host ignored: use a home-network or Tailscale (100.64.0.0/10) IPv4 address")
    }
    return null
}

actual suspend fun <T> withVaultSyncForeground(
    label: String,
    block: suspend () -> T,
): T = block()

actual fun setHomeLanHubAutostart(enabled: Boolean) = hubUserService.configure(enabled)

actual fun homeLanHubAutostartEnabled(): Boolean? = hubUserService.isEnabled()

data class HubSystemctlResult(val status: Int, val output: String = "")

internal enum class HubStopOutcome { STOPPED, STILL_RUNNING }

private data class HubUnitState(val activeState: String, val jobId: UInt) {
    val stopOutcome: HubStopOutcome?
        get() = when {
            jobId != 0u -> null
            activeState == "inactive" || activeState == "failed" -> HubStopOutcome.STOPPED
            activeState == "active" -> HubStopOutcome.STILL_RUNNING
            activeState in setOf("activating", "deactivating", "reloading", "refreshing", "maintenance") -> null
            else -> error("Unknown hub unit activity: $activeState")
        }
}

class HubUserService(
    private val isolation: DesktopIsolation,
    private val configHome: Path,
    private val launcher: () -> String?,
    private val command: (List<String>) -> HubSystemctlResult = ::runHubSystemctl,
) {
    val unitName: String = isolation.instance?.let { "kainos-hub-$it.service" } ?: "kainos-hub.service"
    private val unitFile = configHome.resolve("systemd/user").resolve(unitName)
    private val hasUserService = !isolation.isIsolated || isolation.instance != null

    fun processMode(hubOnly: Boolean, supervisedUnit: String?): HubProcessMode = when {
        !hubOnly -> HubProcessMode.GUI
        supervisedUnit == unitName -> HubProcessMode.SUPERVISED_HUB_ONLY
        else -> HubProcessMode.HUB_ONLY
    }

    fun isEnabled(): Boolean? {
        if (skipUnnamedIsolatedService()) return null
        val result = command(listOf("systemctl", "--user", "is-enabled", unitName))
        return when (result.output.trim()) {
            "enabled", "enabled-runtime" -> {
                check(result.status == 0) { "Could not check $unitName (status ${result.status})" }
                true
            }
            "disabled", "masked", "masked-runtime", "static", "indirect", "linked", "linked-runtime",
            "alias", "generated", "transient", "not-found" -> false
            else -> error("Could not check $unitName (status ${result.status})")
        }
    }

    fun stop() {
        if (skipUnnamedIsolatedService()) return
        check(command(listOf("systemctl", "--user", "stop", unitName)).status == 0) { "Could not stop $unitName" }
    }

    internal suspend fun reconcileStop(): HubStopOutcome {
        if (skipUnnamedIsolatedService()) return HubStopOutcome.STOPPED
        while (true) {
            val result = command(listOf("systemctl", "--user", "show", "--all", "--property=ActiveState", "--property=Job", unitName))
            check(result.status == 0) { "Could not inspect $unitName" }
            val properties = result.output.lineSequence().filter { '=' in it }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val job = checkNotNull(properties["Job"]) { "Missing Job for $unitName" }
            val unit = HubUnitState(
                activeState = checkNotNull(properties["ActiveState"]) { "Missing ActiveState for $unitName" },
                jobId = if (job.isEmpty()) 0u else checkNotNull(job.toUIntOrNull()) { "Invalid Job for $unitName" },
            )
            unit.stopOutcome?.let { return it }
            delay(50)
        }
    }

    fun start() {
        if (skipUnnamedIsolatedService()) return
        check(command(listOf("systemctl", "--user", "start", "--no-block", unitName)).status == 0) {
            "Could not start $unitName"
        }
    }

    fun configure(enabled: Boolean) {
        if (skipUnnamedIsolatedService()) return
        if (!enabled) {
            check(command(listOf("systemctl", "--user", "disable", "--now", unitName)).status == 0) {
                "Could not disable $unitName"
            }
            Files.deleteIfExists(unitFile)
            reload()
            removeLegacyAutostart()
            return
        }
        writeUnit()
        check(command(listOf("systemctl", "--user", "enable", unitName)).status == 0) { "Could not enable $unitName" }
        removeLegacyAutostart()
    }

    /**
     * Rewrites an existing unit written by an older build, so the running GUI moves the
     * enabled service onto the current body (restart limits, environment) without the user
     * toggling autostart. Leaves enablement alone.
     */
    fun refreshUnit() {
        if (skipUnnamedIsolatedService() || !Files.exists(unitFile)) return
        if (writeUnit()) PlaybackTrace.log("HomeSync", "rewrote $unitName from an older build")
    }

    /** Writes the unit body; true when the file changed. */
    private fun writeUnit(): Boolean {
        val executable = checkNotNull(launcher()) { "Cannot find the Kainos launcher" }
        val body = """
            |[Unit]
            |Description=Kainos home sync hub
            |PartOf=graphical-session.target
            |StartLimitIntervalSec=600
            |StartLimitBurst=5
            |
            |[Service]
            |Type=simple
            |ExecStart=${unitValue(executable, escapeDollar = true)} --hub-only
            |Environment=${unitValue("KAINOS_DATA_DIR=${isolation.dataDir}")}
            |Environment=${unitValue("KAINOS_HUB_PORT=${isolation.hubPort}")}
            |Environment=${unitValue("KAINOS_HUB_UNIT=$unitName")}
            |${isolation.instance?.let { "Environment=${unitValue("KAINOS_INSTANCE=$it")}" }.orEmpty()}
            |SuccessExitStatus=143
            |Restart=on-failure
            |RestartSec=5
            |
            |[Install]
            |WantedBy=graphical-session.target
            |
        """.trimMargin()
        Files.createDirectories(unitFile.parent)
        if (Files.exists(unitFile) && Files.readString(unitFile) == body) return false
        Files.writeString(unitFile, body)
        reload()
        return true
    }

    private fun skipUnnamedIsolatedService(): Boolean {
        if (hasUserService) return false
        System.err.println("Hub user service unchanged: isolated instance without KAINOS_INSTANCE")
        return true
    }

    private fun reload() {
        check(command(listOf("systemctl", "--user", "daemon-reload")).status == 0) { "Could not reload user units" }
    }

    private fun removeLegacyAutostart() {
        if (isolation.instance == null) Files.deleteIfExists(configHome.resolve("autostart/kainos-home-sync-hub.desktop"))
    }

    companion object {
        fun current(): HubUserService {
            val home = Path.of(System.getProperty("user.home"))
            val config = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
                ?: home.resolve(".config")
            return HubUserService(DesktopIsolation.current, config, launcher = {
                System.getenv("KAINOS_PLAYER_EXEC")?.takeIf { it.isNotBlank() }
                    ?: listOf(home.resolve(".local/bin/kainos-player"), Path.of("/usr/local/bin/kainos-player"))
                        .firstOrNull(Files::isExecutable)?.toString()
            })
        }
    }
}

private fun unitValue(value: String, escapeDollar: Boolean = false): String {
    require(value.none { it == '\n' || it == '\r' || it == '\u0000' }) { "Invalid systemd unit value" }
    val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%")
    return "\"${if (escapeDollar) escaped.replace("$", "$$") else escaped}\""
}

private fun runHubSystemctl(arguments: List<String>): HubSystemctlResult {
    val process = ProcessBuilder(arguments)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        error("systemctl timed out")
    }
    return HubSystemctlResult(process.exitValue(), process.inputStream.bufferedReader().use { it.readText() })
}

actual suspend fun rematchLocalHeartsAfterVaultSync(): Int {
    // Desktop: local hearts use absolute paths; vault sync keeps those paths stable when
    // the vault root is the music folder. Filename rematch is primarily an Android need.
    return 0
}

actual suspend fun scheduleBackgroundListeningDelivery() = Unit

actual suspend fun readLocalArtworkBytes(location: String, maxBytes: Int): ByteArray? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val path = if (location.startsWith("file:")) Path.of(java.net.URI(location)) else Path.of(location)
            if (!Files.isRegularFile(path) || Files.size(path) > maxBytes) null else Files.readAllBytes(path)
        }.getOrNull()
    }

actual suspend fun cacheRemoteArtwork(key: String, bytes: ByteArray): String? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { writeRemoteArtwork(homeLanConfigDir().resolve("meta-cache").resolve("remote-art"), key, bytes) }.getOrNull()
    }

/** Keeps a handful of recent covers; [key] is a hex hash, so it is a safe file name. */
internal fun writeRemoteArtwork(dir: Path, key: String, bytes: ByteArray): String? {
    if (!key.matches(Regex("[0-9a-f]{8,64}"))) return null
    Files.createDirectories(dir)
    val target = dir.resolve("$key.img")
    if (!Files.isRegularFile(target) || Files.size(target) != bytes.size.toLong()) {
        val tmp = dir.resolve("$key.img.tmp")
        Files.write(tmp, bytes)
        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }
    Files.list(dir).use { files ->
        files.filter { it != target && it.fileName.toString().endsWith(".img") }
            .sorted(compareByDescending { Files.getLastModifiedTime(it) })
            .skip(REMOTE_ART_KEEP.toLong())
            .forEach { runCatching { Files.delete(it) } }
    }
    return target.toUri().toASCIIString()
}

private const val REMOTE_ART_KEEP = 8
