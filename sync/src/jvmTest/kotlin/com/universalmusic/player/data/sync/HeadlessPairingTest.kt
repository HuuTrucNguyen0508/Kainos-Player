package com.universalmusic.player.data.sync

import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.platform.HomeLanHubConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadlessPairingTest {
    private val hubPin = CertFingerprint.parse("aa".repeat(32))!!
    private val phonePin = CertFingerprint.parse("bb".repeat(32))!!
    private val root: Path = Files.createTempDirectory("kainos-headless-pairing")
    private val dir = pairingRequestDir(root)
    private val missingAttemptId = "00".repeat(16)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = CopyOnWriteArrayList<String>()

    private var settings = AppSettings(homeLanSyncEnabled = true, homeLanSyncRole = HomeLanSyncRole.HUB, homeLanSyncDeviceId = "server")
    private var pairing: PairingHost? = null
    private val service = HomeLanSyncService(scope, { settings }, { settings = it(settings) },
        LibraryRepository(), KainosPlaylistRepository(),
        hubFactory = { config: HomeLanHubConfig ->
            pairing = config.pairing
            object : HomeLanSyncHub {
                override var isListening = false
                override suspend fun start() { isListening = true }
                override suspend fun stop() { isListening = false }
                override fun touchActivity() = Unit
                override fun lastActivityAtMs(): Long? = null
            }
        },
        clientFactory = { error("No sync client needed") }, pairingClientFactory = noPairingClient(),
        identity = FixedDeviceIdentity(hubPin.hex),
        vaultStore = JvmHomeLanVaultStore({ null }, root.resolve("vault-state.json")),
        refreshLocalLibrary = {}, isDesktop = true, hubPort = 43822, deviceName = { "trucserver" },
        lanAddress = { "100.100.80.93" })

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    @Test
    fun theRevealedCodeConfirmsFromTheCommandLineAndPairs() = withHub { nonce ->
        val code = assertNotNull(service.incomingPairing.value?.code)
        host().confirmFromPhone(phonePin, attemptId()).ok()
        val (status, message) = request(HeadlessPairingAction.CONFIRM, code.digits)
        assertEquals(0, status, message)
        assertEquals("Paired with Phone.", message)
        assertEquals(listOf(phonePin), settings.homeLanSyncPeers.map { it.fingerprint })
        waitFor { logs.any { it == "Paired with Phone." } }
        assertTrue(logs.any { it.startsWith("Pairing request from Phone") }, logs.toString())
        assertTrue(logs.any { "Pairing code for Phone: ${code.digits}" in it }, logs.toString())
        assertTrue(logs.none { nonce.toHex() in it || phonePin.hex in it || hubPin.hex in it }, logs.toString())
        assertTrue(publishedFiles().isEmpty())
    }

    @Test
    fun confirmingBeforeThePhoneLeavesTheAttemptWaitingForThePhone() = withHub {
        val code = assertNotNull(service.incomingPairing.value?.code)
        val (status, message) = request(HeadlessPairingAction.CONFIRM, code.digits)
        assertEquals(0, status, message)
        assertContains(message, "Confirm on that device to finish")
        assertTrue(service.incomingPairing.value!!.pcConfirmed)
        host().confirmFromPhone(phonePin, attemptId()).ok()
        assertEquals(listOf(phonePin), settings.homeLanSyncPeers.map { it.fingerprint })
    }

    @Test
    fun aWrongCodeRejectsTheAttemptAndPairsNothing() = withHub {
        val code = assertNotNull(service.incomingPairing.value?.code)
        val wrong = ((code.digits.toInt() + 1) % 1_000_000).toString().padStart(6, '0')
        val (status, message) = request(HeadlessPairingAction.CONFIRM, wrong)
        assertEquals(1, status)
        assertContains(message, "does not match")
        assertNull(service.incomingPairing.value)
        assertEquals(emptyList(), settings.homeLanSyncPeers)
    }

    @Test
    fun rejectEndsTheAttempt() = withHub {
        val (status, message) = request(HeadlessPairingAction.REJECT)
        assertEquals(0, status, message)
        assertEquals("Rejected pairing with Phone.", message)
        assertNull(service.incomingPairing.value)
        assertEquals(emptyList(), settings.homeLanSyncPeers)
    }

    @Test
    fun aStaleAttemptIdCannotConfirmOrRejectTheCurrentAttempt() = withHub { nonce ->
        val oldAttempt = attemptId()
        host().cancel(phonePin, oldAttempt).ok()
        val newAttempt = host().start(phonePin, PairStartRequest("phone", "Phone", pairingCommit(nonce).toHex())).ok()
        host().reveal(phonePin, PairRevealRequest(newAttempt.attemptId, nonce.toHex())).ok()
        val pending = assertNotNull(service.incomingPairing.value)
        val code = assertNotNull(pending.code).digits

        for ((action, suppliedCode) in listOf(
            HeadlessPairingAction.CONFIRM to code,
            HeadlessPairingAction.CONFIRM to "000000",
            HeadlessPairingAction.REJECT to null,
        )) {
            val (status, message) = request(action, suppliedCode, oldAttempt)
            assertEquals(1, status)
            assertContains(message, "no longer active")
            assertEquals(pending, service.incomingPairing.value)
        }
        assertTrue(settings.homeLanSyncPeers.isEmpty())
    }

    @Test
    fun aPeerNameIsEscapedInTheCommandOutputAndHubLog() = withHub(peerName = "Phone\n\r\u001b\u2028\u2029") {
        val escaped = "Phone\\u000a\\u000d\\u001b\\u2028\\u2029"
        val id = attemptId()
        val code = assertNotNull(service.incomingPairing.value?.code).digits
        assertTrue(logs.any { "$escaped: $code (attempt $id)" in it })
        val (status, message) = request(HeadlessPairingAction.REJECT)
        assertEquals(0, status, message)
        assertEquals("Rejected pairing with $escaped.", message)
        waitFor { logs.any { "ended without pairing" in it } }
        assertTrue(logs.all { line -> line.none { it.isISOControl() || it == '\u2028' || it == '\u2029' } })
    }

    @Test
    fun aMissingAttemptIdIsAUsageError() {
        for (action in listOf(HeadlessPairingAction.REJECT, HeadlessPairingAction.CONFIRM)) {
            val (status, message) = requestHeadlessPairing(dir, action, code = "123456")
            assertEquals(2, status)
            assertContains(message, "attempt ID")
        }
        assertFalse(Files.exists(dir))
    }

    @Test
    fun theLinkCommandPrintsTheHubsPairingLink() = withHub(startAttempt = false) {
        val (status, message) = request(HeadlessPairingAction.LINK)
        assertEquals(0, status, message)
        assertEquals(service.pairingLink(), message)
        assertEquals("100.100.80.93", parseHubPairingLink(message).getOrThrow().host)
    }

    @Test
    fun confirmingWithNoAttemptFails() = withHub(startAttempt = false) {
        val (status, message) = request(HeadlessPairingAction.CONFIRM, "123456")
        assertEquals(1, status)
        assertContains(message, "No pairing is in progress")
    }

    @Test
    fun aMalformedCodeIsRefusedBeforeAnythingIsWritten() {
        for (code in listOf(null, "12345", "1234567", "12a456")) {
            val (status, _) = requestHeadlessPairing(dir, HeadlessPairingAction.CONFIRM, missingAttemptId, code, timeoutMs = 100)
            assertEquals(2, status, code.toString())
        }
        assertTrue(publishedFiles().isEmpty())
    }

    @Test
    fun withNoHubTheCommandTimesOutAndTakesItsRequestBack() {
        val (status, message) = requestHeadlessPairing(dir, HeadlessPairingAction.REJECT, missingAttemptId, timeoutMs = 300, pollMs = 20)
        assertEquals(1, status)
        assertContains(message, "No hub answered")
        assertTrue(publishedFiles().isEmpty())
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(dir))
    }

    @Test
    fun aStaleRequestIsDroppedUnanswered() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it },
            clock = { System.currentTimeMillis() + HEADLESS_PAIRING_REQUEST_TTL_MS + 5_000 }, pollMs = 20)
        val running = scope.launch { approver.run() }
        val (status, message) = withContext(Dispatchers.IO) {
            requestHeadlessPairing(dir, HeadlessPairingAction.REJECT, missingAttemptId, timeoutMs = 500, pollMs = 20)
        }
        running.cancel()
        assertEquals(1, status)
        assertContains(message, "No hub answered")
        assertTrue(logs.any { it.startsWith("Ignored a pairing request from") }, logs.toString())
    }

    @Test
    fun unsafeAndOversizedRequestsAreIgnored() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it })
        approver.prepare()
        val writable = dir.resolve("request-${"01".repeat(16)}.json")
        Files.writeString(writable, "{}")
        Files.setPosixFilePermissions(writable, PosixFilePermissions.fromString("rw-rw-rw-"))
        val oversized = dir.resolve("request-${"02".repeat(16)}.json")
        Files.writeString(oversized, "x".repeat(4_097))
        Files.setPosixFilePermissions(oversized, PosixFilePermissions.fromString("rw-------"))
        val link = dir.resolve("request-${"03".repeat(16)}.json")
        val unrelatedFile = Files.writeString(root.resolve("unrelated"), "unchanged")
        Files.createSymbolicLink(link, unrelatedFile)

        approver.answerPending()

        assertEquals(List(3) { "Ignored a pairing request that is not a bounded owner-only regular file" }, logs)
        assertTrue(publishedFiles().isEmpty())
        assertEquals("unchanged", Files.readString(unrelatedFile))
    }

    @Test
    fun writableDataAndRequestDirectoriesRefuseHeadlessApproval() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir)
        approver.prepare()
        for (unsafeDir in listOf(root, dir)) {
            val original = Files.getPosixFilePermissions(unsafeDir)
            val writable = PosixFilePermissions.fromString("rwxrwxrwx")
            Files.setPosixFilePermissions(unsafeDir, writable)
            try {
                assertFailsWith<IllegalStateException> { approver.prepare() }
                assertFailsWith<IllegalStateException> { approver.answerPending() }
                assertFailsWith<IllegalStateException> { requestHeadlessPairing(dir, HeadlessPairingAction.LINK) }
                assertEquals(writable, Files.getPosixFilePermissions(unsafeDir))
                assertTrue(publishedFiles().isEmpty())
            } finally {
                Files.setPosixFilePermissions(unsafeDir, original)
            }
        }
    }

    @Test
    fun umaskWritableHomeLanIsTightenedOnlyUnderAPrivateDataDir() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir)
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"))
        Files.createDirectories(dir.parent, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxrwxr-x")))
        Files.setPosixFilePermissions(dir.parent, PosixFilePermissions.fromString("rwxrwxr-x"))

        approver.prepare()
        assertEquals(PosixFilePermissions.fromString("rwxr-xr-x"), Files.getPosixFilePermissions(dir.parent))

        Files.setPosixFilePermissions(dir.parent, PosixFilePermissions.fromString("rwxrwxr-x"))
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxrwxrwx"))
        try {
            assertFailsWith<IllegalStateException> { approver.prepare() }
            assertEquals(PosixFilePermissions.fromString("rwxrwxr-x"), Files.getPosixFilePermissions(dir.parent))
        } finally {
            Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun simultaneousCommandsHaveIndependentRequestsAndResults() = runBlocking {
        service.hydrateFromSettings(settings)
        service.startHubIfNeeded()
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it })
        approver.prepare()
        val link = async(Dispatchers.IO) {
            requestHeadlessPairing(dir, HeadlessPairingAction.LINK, pollMs = 20)
        }
        val reject = async(Dispatchers.IO) {
            requestHeadlessPairing(dir, HeadlessPairingAction.REJECT, missingAttemptId, pollMs = 20)
        }
        waitFor { publishedFiles().count { it.startsWith("request-") } == 2 }
        approver.answerPending()

        assertEquals(0 to service.pairingLink(), link.await())
        val (status, message) = reject.await()
        assertEquals(1, status)
        assertContains(message, "No pairing is in progress")
        assertTrue(publishedFiles().isEmpty())
    }

    private fun publishedFiles(): List<String> =
        if (Files.notExists(dir)) emptyList()
        else Files.newDirectoryStream(dir).use { entries ->
            entries.map { it.fileName.toString() }.filter { it.endsWith(".json") }
        }

    private fun withHub(
        startAttempt: Boolean = true,
        peerName: String = "Phone",
        block: suspend (ByteArray) -> Unit,
    ) = runBlocking {
        service.hydrateFromSettings(settings)
        service.startHubIfNeeded()
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it }, pollMs = 20)
        approver.prepare()
        val running = scope.launch { approver.run() }
        val nonce = ByteArray(PAIRING_NONCE_BYTES) { 7 }
        if (startAttempt) {
            val started = host().start(phonePin, PairStartRequest("phone", peerName, pairingCommit(nonce).toHex())).ok()
            host().reveal(phonePin, PairRevealRequest(started.attemptId, nonce.toHex())).ok()
            waitFor { logs.any { it.startsWith("Pairing code for ") } }
        }
        try {
            block(nonce)
        } finally {
            running.cancel()
        }
    }

    private suspend fun request(
        action: HeadlessPairingAction,
        code: String? = null,
        attemptId: String = service.incomingPairing.value?.attemptId ?: missingAttemptId,
    ) = withContext(Dispatchers.IO) {
        requestHeadlessPairing(dir, action, attemptId, code, timeoutMs = 5_000, pollMs = 20)
    }

    private fun host() = checkNotNull(pairing)

    private fun attemptId() = checkNotNull(service.incomingPairing.value).attemptId

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out; logs: $logs" }
            Thread.sleep(10)
        }
    }

    private fun <T> PairingReply<T>.ok(): T = when (this) {
        is PairingReply.Ok -> value
        is PairingReply.Refused -> error(toString())
    }
}
