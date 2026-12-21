package com.universalmusic.player.data.sync

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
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


/** A request older than this is dropped unread, so a confirmation typed before a restart never lands on a later attempt. */
const val HEADLESS_PAIRING_REQUEST_TTL_MS = 15_000L

private val json = Json { ignoreUnknownKeys = true }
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
            answerPending()
            delay(pollMs)
        }
    }

    /** Creates the private inbox and checks its ownership before polling. */
    fun prepare() {
        ensurePairingRequestDir(dir)
        Files.newDirectoryStream(dir, "claimed-*.json").use { files ->
            for (file in files) {
                if (claimedName.matches(file.fileName.toString())) discardExpired(file)
            }
        }
    }

    /** Claims each published request by rename before reading it and writes its matching result. */
    suspend fun answerPending() {
        validatePairingRequestDir(dir)
        Files.newDirectoryStream(dir).use { files ->
            for (file in files) {
                val name = file.fileName.toString()
                val requestId = requestName.matchEntire(name)?.groupValues?.get(1)
                try {
                    if (requestId == null) {
                        if (finishedName.matches(name)) discardExpired(file)
                        continue
                    }
                    val claim = dir.resolve("claimed-$requestId.json")
                    Files.move(file, claim, ATOMIC_MOVE)
                    try {
                        val request = readRequest(claim, requestId) ?: continue
                        val result = answer(request)
                        log(result.message)
                        writeOwnerOnly(dir.resultFile(requestId), json.encodeToString(HeadlessPairingResult.serializer(), result))
                    } finally {
                        Files.deleteIfExists(claim)
                    }
                } catch (_: NoSuchFileException) {
                    // A client timed out or another poller already claimed this request.
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    log("Pairing request could not be handled: ${error.message ?: error}")
                }
            }
        }
    }

    private fun discardExpired(file: Path) {
        if (clock() - Files.getLastModifiedTime(file, NOFOLLOW_LINKS).toMillis() > HEADLESS_PAIRING_REQUEST_TTL_MS) {
            Files.deleteIfExists(file)
        }
    }

    private fun readRequest(file: Path, requestId: String): HeadlessPairingRequest? {
        val text = readPrivatePairingFile(file) ?: return null.also {
            log("Ignored a pairing request that is not a bounded owner-only regular file")
        }
        val request = runCatching { json.decodeFromString(HeadlessPairingRequest.serializer(), text) }.getOrNull()
            ?.takeIf { it.requestId == requestId }
            ?: return null.also { log("Ignored a malformed pairing request") }
        val age = clock() - request.createdAtMs
        if (age !in -5_000L..HEADLESS_PAIRING_REQUEST_TTL_MS) {
            log("Ignored a pairing request from ${age / 1_000} s ago")
            return null
        }
        return request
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
    ensurePairingRequestDir(dir)
    val requestId = ByteArray(16).also(SecureRandom()::nextBytes).toHex()
    val request = HeadlessPairingRequest(requestId, action, attemptId, code, clock())
    val requestFile = dir.resolve("request-$requestId.json")
    val resultFile = dir.resultFile(requestId)
    try {
        writeOwnerOnly(requestFile, json.encodeToString(HeadlessPairingRequest.serializer(), request))
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            val text = readPrivatePairingFile(resultFile)
            val result = text?.let { runCatching { json.decodeFromString(HeadlessPairingResult.serializer(), it) }.getOrNull() }
            if (result?.requestId == requestId) return (if (result.ok) 0 else 1) to result.message
            Thread.sleep(pollMs)
        }
        return 1 to "No hub answered within ${timeoutMs / 1_000} s. Is `kainos-player --hub-only` running with this data dir?"
    } finally {
        Files.deleteIfExists(requestFile)
        Files.deleteIfExists(resultFile)
    }
}

private fun Path.resultFile(requestId: String): Path = resolve("result-$requestId.json")

private val requestName = Regex("request-([0-9a-f]{32})[.]json")
private val claimedName = Regex("claimed-[0-9a-f]{32}[.]json")
private val finishedName = Regex("result-[0-9a-f]{32}[.]json")

/** Writes beside [target] and publishes atomically so a reader never sees half a file. */
private fun writeOwnerOnly(target: Path, text: String) {
    val tmp = Files.createTempFile(target.parent, ".${target.fileName}-", ".tmp", PosixFilePermissions.asFileAttribute(ownerOnlyFile))
    try {
        Files.writeString(tmp, text)
        Files.move(tmp, target, ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(tmp)
    }
}

private val pairingId = Regex("[0-9a-f]{32}")

private fun isPairingCode(code: String): Boolean = code.length == 6 && code.all { it in '0'..'9' }

private fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
}
