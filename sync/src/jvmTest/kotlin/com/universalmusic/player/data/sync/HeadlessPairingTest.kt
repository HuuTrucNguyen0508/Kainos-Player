package com.universalmusic.player.data.sync

import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.platform.HomeLanHubConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadlessPairingTest {
    private val hubPin = CertFingerprint.parse("aa".repeat(32))!!
    private val phonePin = CertFingerprint.parse("bb".repeat(32))!!
    private val root: Path = Files.createTempDirectory("kainos-headless-pairing")
    private val dir = pairingRequestDir(root)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = Collections.synchronizedList(mutableListOf<String>())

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
        assertFalse(Files.exists(dir.resolve("request.json")))
        assertFalse(Files.exists(dir.resolve("result.json")))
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
            val (status, _) = requestHeadlessPairing(dir, HeadlessPairingAction.CONFIRM, code, timeoutMs = 100)
            assertEquals(2, status, code.toString())
        }
        assertFalse(Files.exists(dir.resolve("request.json")))
    }

    @Test
    fun withNoHubTheCommandTimesOutAndTakesItsRequestBack() {
        val (status, message) = requestHeadlessPairing(dir, HeadlessPairingAction.REJECT, timeoutMs = 300, pollMs = 20)
        assertEquals(1, status)
        assertContains(message, "No hub answered")
        assertFalse(Files.exists(dir.resolve("request.json")))
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(dir))
    }

    @Test
    fun aStaleRequestIsDroppedUnanswered() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it },
            clock = { System.currentTimeMillis() + HEADLESS_PAIRING_REQUEST_TTL_MS + 5_000 }, pollMs = 20)
        val running = scope.launch { approver.run() }
        val (status, message) = withContext(Dispatchers.IO) {
            requestHeadlessPairing(dir, HeadlessPairingAction.REJECT, timeoutMs = 500, pollMs = 20)
        }
        running.cancel()
        assertEquals(1, status)
        assertContains(message, "No hub answered")
        assertTrue(logs.any { it.startsWith("Ignored a pairing request from") }, logs.toString())
    }

    @Test
    fun aRequestOthersCanWriteIsIgnored() = runBlocking {
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it })
        approver.prepare()
        val file = dir.resolve("request.json")
        Files.writeString(file, """{"requestId":"x","action":"REJECT","createdAtMs":${System.currentTimeMillis()}}""")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-rw-"))
        approver.answerPending()
        assertEquals(listOf("Ignored a pairing request that is not an owner-only file"), logs)
        assertFalse(Files.exists(file))
        assertFalse(Files.exists(dir.resolve("result.json")))
    }

    private fun withHub(startAttempt: Boolean = true, block: suspend (ByteArray) -> Unit) = runBlocking {
        service.hydrateFromSettings(settings)
        service.startHubIfNeeded()
        val approver = HeadlessPairingApprover(service, dir, log = { logs += it }, pollMs = 20)
        approver.prepare()
        val running = scope.launch { approver.run() }
        val nonce = ByteArray(PAIRING_NONCE_BYTES) { 7 }
        if (startAttempt) {
            val started = host().start(phonePin, PairStartRequest("phone", "Phone", pairingCommit(nonce).toHex())).ok()
            host().reveal(phonePin, PairRevealRequest(started.attemptId, nonce.toHex())).ok()
            waitFor { logs.any { it.startsWith("Pairing code for Phone") } }
        }
        try {
            block(nonce)
        } finally {
            running.cancel()
        }
    }

    private suspend fun request(action: HeadlessPairingAction, code: String? = null) = withContext(Dispatchers.IO) {
        requestHeadlessPairing(dir, action, code, timeoutMs = 5_000, pollMs = 20)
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
