package com.universalmusic.player.data.sync

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Pairing approval for a hub with no window (`kainos-player --hub-only`). The hub logs each
 * attempt, and the same user on the same machine answers it with `kainos-player --pair-confirm
 * <attempt-id> <code>` or `--pair-reject <attempt-id>`: a short-lived process writes one request file into the data dir
 * ([pairingRequestDir], owner-only), the hub polls it, checks it against the attempt it is showing
 * and answers in a result file. Nothing listens on the network for this.
 */
enum class HeadlessPairingAction { CONFIRM, REJECT, LINK }

@Serializable
internal data class HeadlessPairingRequest(
    val requestId: String,
    val action: HeadlessPairingAction,
    val attemptId: String? = null,
    val code: String? = null,
    val createdAtMs: Long,
)

@Serializable
internal data class HeadlessPairingResult(
    val requestId: String,
    val ok: Boolean,
    val message: String,
)

private const val REQUEST_FILE = "request.json"
private const val RESULT_FILE = "result.json"
private const val MAX_FILE_BYTES = 4_096L

/** A request older than this is dropped unread, so a confirmation typed before a restart never lands on a later attempt. */
const val HEADLESS_PAIRING_REQUEST_TTL_MS = 15_000L

private val json = Json { ignoreUnknownKeys = true }
private val ownerOnlyDir = PosixFilePermissions.fromString("rwx------")
private val ownerOnlyFile = PosixFilePermissions.fromString("rw-------")

fun pairingRequestDir(dataDir: Path): Path = dataDir.resolve("home-lan").resolve("pairing-requests")

/** The hub side: logs attempts and answers requests. One per hub-only process. */
class HeadlessPairingApprover(
    private val controller: HomeLanSyncController,
    private val dir: Path,
    private val log: (String) -> Unit = ::println,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pollMs: Long = 1_000,
) {
    private var lastLogged: PairingAttempt? = null

    /** Logs attempts and answers requests until cancelled. */
    suspend fun run() = coroutineScope {
        prepare()
        launch { controller.incomingPairing.collect(::logAttempt) }
        while (isActive) {
            try {
                answerPending()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("Pairing request could not be handled: ${error.message ?: error}")
            }
            delay(pollMs)
        }
    }

    /** Makes the owner-only directory and drops whatever an earlier process left behind. */
    fun prepare() {
        ensureOwnerOnlyDir(dir)
        Files.deleteIfExists(dir.resolve(REQUEST_FILE))
        Files.deleteIfExists(dir.resolve(RESULT_FILE))
    }

    /** Reads, removes and answers the pending request, if any. */
    suspend fun answerPending() {
        val request = takeRequest() ?: return
        val result = answer(request)
        log(result.message)
        writeOwnerOnly(dir.resolve(RESULT_FILE), json.encodeToString(HeadlessPairingResult.serializer(), result))
    }

    private fun takeRequest(): HeadlessPairingRequest? {
        val file = dir.resolve(REQUEST_FILE)
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null
        try {
            if (!isOwnerOnlyRegularFile(file)) {
                log("Ignored a pairing request that is not an owner-only file")
                return null
            }
            val text = Files.readString(file)
            val request = runCatching { json.decodeFromString(HeadlessPairingRequest.serializer(), text) }.getOrNull()
                ?: return null.also { log("Ignored a malformed pairing request") }
            val age = clock() - request.createdAtMs
            if (age !in -5_000L..HEADLESS_PAIRING_REQUEST_TTL_MS) {
                log("Ignored a pairing request from ${age / 1_000} s ago")
                return null
            }
            return request
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private suspend fun answer(request: HeadlessPairingRequest): HeadlessPairingResult {
        fun result(ok: Boolean, message: String) = HeadlessPairingResult(request.requestId, ok, message)
        if (request.action == HeadlessPairingAction.LINK) {
            val link = controller.pairingLink() ?: return result(false, "The hub is not listening, so it has no pairing link.")
            return result(true, link)
        }
        val attempt = controller.incomingPairing.value
            ?: return result(false, "No pairing is in progress. Start pairing on the other device first.")
        if (request.attemptId != attempt.attemptId) {
            return result(false, "That pairing attempt is no longer active. Use the attempt ID shown by the hub.")
        }
        val peerName = attempt.peerName.escapePeerNameForLog()
        return when (request.action) {
            HeadlessPairingAction.REJECT -> controller.rejectIncomingPairing(attempt.attemptId).fold(
                onSuccess = { result(true, "Rejected pairing with $peerName.") },
                onFailure = { result(false, "Could not reject pairing with $peerName: ${it.message ?: it}") },
            )
            HeadlessPairingAction.CONFIRM -> {
                val shown = attempt.code
                    ?: return result(false, "$peerName has not revealed its code yet. Try again in a moment.")
                val typed = request.code?.takeIf(::isPairingCode)
                    ?: return result(false, "Give the six-digit code the other device shows.")
                if (!constantTimeEquals(typed, shown.digits)) {
                    // A wrong code may mean someone else's attempt is in the way: end it rather than retry.
                    controller.rejectIncomingPairing(attempt.attemptId)
                    return result(false, "Code $typed does not match the pairing from $peerName. " +
                        "Pairing rejected; start again on the other device.")
                }
                controller.confirmIncomingPairing(attempt.attemptId).fold(
                    onSuccess = {
                        val stillPending = controller.incomingPairing.value?.attemptId == attempt.attemptId
                        result(true, if (stillPending) {
                            "Confirmed pairing with $peerName. Confirm on that device to finish."
                        } else {
                            "Paired with $peerName."
                        })
                    },
                    onFailure = { result(false, "Could not confirm pairing with $peerName: ${it.message ?: it}") },
                )
            }
            HeadlessPairingAction.LINK -> error("handled above")
        }
    }

    /** Logs the peer's name and, once revealed, the six-digit code; never a nonce or a key. */
    private fun logAttempt(attempt: PairingAttempt?) {
        val previous = lastLogged
        lastLogged = attempt
        if (previous != null && previous.attemptId != attempt?.attemptId) {
            val paired = controller.trust.value.peers.any {
                it.deviceId == previous.peerDeviceId && it.fingerprint == previous.peerFingerprint
            }
            log(if (paired) "Paired with ${previous.peerName.escapePeerNameForLog()}." else "Pairing with ${previous.peerName.escapePeerNameForLog()} ended without pairing.")
        }
        if (attempt == null) return
        val peerName = attempt.peerName.escapePeerNameForLog()
        val same = previous?.takeIf { it.attemptId == attempt.attemptId }
        if (same == null) log("Pairing request from $peerName. Waiting for its code.")
        if (attempt.code != null && same?.code == null) logCode(attempt)
        if (attempt.phoneConfirmed && same?.phoneConfirmed != true) log("$peerName confirmed its side.")
    }

    private fun logCode(attempt: PairingAttempt) {
        val peerName = attempt.peerName.escapePeerNameForLog()
        val attemptId = attempt.attemptId
        log("Pairing code for $peerName: ${attempt.code} (attempt $attemptId). " +
            "If the other device shows the same code, run `kainos-player --pair-confirm $attemptId ${attempt.code}`; " +
            "otherwise run `kainos-player --pair-reject $attemptId`.")
    }
}

/** The CLI side: writes one request and waits for the hub's answer. Returns (exit status, message). */
fun requestHeadlessPairing(
    dir: Path,
    action: HeadlessPairingAction,
    attemptId: String? = null,
    code: String? = null,
    timeoutMs: Long = 5_000,
    clock: () -> Long = System::currentTimeMillis,
    pollMs: Long = 100,
): Pair<Int, String> {
    if (action != HeadlessPairingAction.LINK && (attemptId == null || !pairingId.matches(attemptId))) {
        return 2 to "Give the attempt ID shown by the hub. Use --pair-confirm <attempt-id> <code> or --pair-reject <attempt-id>."
    }
    if (action == HeadlessPairingAction.CONFIRM && (code == null || !isPairingCode(code))) {
        return 2 to "Give the six-digit code the other device shows. Use --pair-confirm <attempt-id> <code>."
    }
    ensureOwnerOnlyDir(dir)
    val requestId = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val request = HeadlessPairingRequest(requestId, action, attemptId, code, clock())
    val requestFile = dir.resolve(REQUEST_FILE)
    val resultFile = dir.resolve(RESULT_FILE)
    Files.deleteIfExists(resultFile)
    writeOwnerOnly(requestFile, json.encodeToString(HeadlessPairingRequest.serializer(), request))
    val deadline = clock() + timeoutMs
    while (clock() < deadline) {
        readResult(resultFile)?.takeIf { it.requestId == requestId }?.let { result ->
            Files.deleteIfExists(resultFile)
            return (if (result.ok) 0 else 1) to result.message
        }
        Thread.sleep(pollMs)
    }
    // Take the request back so a hub that starts later never acts on it.
    runCatching {
        val pending = Files.readString(requestFile)
        if (requestId in pending) Files.deleteIfExists(requestFile)
    }
    return 1 to "No hub answered within ${timeoutMs / 1_000} s. Is `kainos-player --hub-only` running with this data dir?"
}

private fun readResult(file: Path): HeadlessPairingResult? = try {
    if (!isOwnerOnlyRegularFile(file)) null
    else runCatching { json.decodeFromString(HeadlessPairingResult.serializer(), Files.readString(file)) }.getOrNull()
} catch (_: NoSuchFileException) {
    null
}

private fun ensureOwnerOnlyDir(dir: Path) {
    Files.createDirectories(dir)
    if (Files.isSymbolicLink(dir)) error("$dir must not be a symbolic link")
    if (supportsPosix(dir)) Files.setPosixFilePermissions(dir, ownerOnlyDir)
}

/** Writes beside [target] and moves it into place, so a reader never sees half a file. */
private fun writeOwnerOnly(target: Path, text: String) {
    val tmp = target.resolveSibling("${target.fileName}.${ProcessHandle.current().pid()}.tmp")
    Files.deleteIfExists(tmp)
    try {
        if (supportsPosix(target.parent)) {
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(ownerOnlyFile))
        } else {
            Files.createFile(tmp)
        }
    } catch (_: FileAlreadyExistsException) {
        error("Could not create $tmp")
    }
    Files.writeString(tmp, text)
    try {
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun isOwnerOnlyRegularFile(file: Path): Boolean {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false
    if (Files.size(file) > MAX_FILE_BYTES) return false
    if (!supportsPosix(file)) return true
    val owner = Files.getOwner(file, LinkOption.NOFOLLOW_LINKS).name
    val permissions = Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
    return owner == System.getProperty("user.name") && permissions.none { it in groupOrOther }
}

private val groupOrOther = setOf(
    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE,
)

private fun supportsPosix(path: Path): Boolean =
    "posix" in path.fileSystem.supportedFileAttributeViews()

private val pairingId = Regex("[0-9a-f]{32}")

private fun isPairingCode(code: String): Boolean = code.length == 6 && code.all { it in '0'..'9' }

private fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
}
