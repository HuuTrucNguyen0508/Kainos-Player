package com.universalmusic.player.data.sync

import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.settings.AppSettings
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A PC that stops being the hub and syncs through another one, such as an always-on server. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeLanRoleTest {
    private val directory = Files.createTempDirectory("kainos-role").toFile()
    private val phone = PairedPeer("phone", "Phone", CertFingerprint.parse("bb".repeat(32))!!, pairedAtMs = 1L)
    private var settings = AppSettings(homeLanSyncEnabled = true, homeLanSyncRole = HomeLanSyncRole.AUTO,
        homeLanSyncDeviceId = "pc", homeLanSyncPeers = listOf(phone), homeLanSyncHubAutostart = true)
    private var unitEnabled: Boolean? = true
    private val autostartCalls = mutableListOf<Boolean>()
    private var hubStarts = 0
    private var hubStops = 0

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun service(
        scope: CoroutineScope,
        isDesktop: Boolean = true,
        requireOwnership: suspend () -> Unit = {},
        beforeSave: suspend (AppSettings) -> Unit = {},
    ) = HomeLanSyncService(scope, { settings }, { transform ->
        val next = transform(settings)
        beforeSave(next)
        settings = next
    },
        LibraryRepository(), KainosPlaylistRepository(),
        hubFactory = {
            object : HomeLanSyncHub {
                override var isListening = false
                override suspend fun start() { isListening = true; hubStarts++ }
                override suspend fun stop() { isListening = false; hubStops++ }
                override fun touchActivity() = Unit
                override fun lastActivityAtMs(): Long? = null
            }
        },
        clientFactory = { error("No sync client needed") }, pairingClientFactory = noPairingClient(),
        identity = FixedDeviceIdentity("aa".repeat(32)),
        vaultStore = JvmHomeLanVaultStore({ null }, directory.resolve("vault-state.json").toPath()),
        refreshLocalLibrary = {}, isDesktop = isDesktop, hubPort = 43824, lanAddress = { "192.168.1.20" }, deviceName = { "studio" },
        configureHubAutostart = { enabled -> autostartCalls += enabled; unitEnabled = enabled },
        hubAutostartEnabled = { unitEnabled }, requireLocalHubOwnership = requireOwnership)

    @Test
    fun syncingThroughAnotherHubStopsThisHubAndItsLoginStartAndOffersNoPairingLink() = runTest {
        val service = service(backgroundScope)
        service.hydrateFromSettings(settings)
        service.startHubIfNeeded()
        assertTrue(service.status.value.hubListening)
        assertNotNull(service.pairingLink())

        service.setRole(HomeLanSyncRole.CLIENT)

        assertEquals(HomeLanSyncRole.CLIENT, settings.homeLanSyncRole)
        assertEquals(HomeLanSyncRole.CLIENT, service.status.value.role)
        assertFalse(service.status.value.hubListening)
        assertEquals(1, hubStops)
        assertNull(service.pairingLink())
        assertEquals(listOf(false), autostartCalls)
        assertEquals(false, settings.homeLanSyncHubAutostart)
        assertNull(service.status.value.hubAutostartError)
        // Neither a resume nor Sync now brings the hub back.
        service.startHubIfNeeded()
        assertEquals(1, hubStarts)
        assertEquals("Not paired", service.syncNow().exceptionOrNull()?.message)
        assertEquals(1, hubStarts)
        // Paired devices are kept for when this PC is the hub again.
        assertEquals(listOf(phone), settings.homeLanSyncPeers)
    }

    @Test
    fun aClientRefusesToStartAHubAtLogin() = runTest {
        settings = settings.copy(homeLanSyncRole = HomeLanSyncRole.CLIENT, homeLanSyncHubAutostart = false)
        unitEnabled = false
        val service = service(backgroundScope)
        service.hydrateFromSettings(settings)
        assertTrue(service.setHubAutostartEnabled(true).isFailure)
        assertEquals(emptyList(), autostartCalls)
        assertEquals(false, settings.homeLanSyncHubAutostart)
        assertNotNull(service.status.value.hubAutostartError)
    }

    @Test
    fun becomingTheHubAgainStartsTheHubAndLeavesLoginStartAlone() = runTest {
        settings = settings.copy(homeLanSyncRole = HomeLanSyncRole.CLIENT, homeLanSyncHubAutostart = false)
        unitEnabled = false
        val service = service(backgroundScope)
        service.hydrateFromSettings(settings)
        service.startHubIfNeeded()
        assertEquals(0, hubStarts)

        service.setRole(HomeLanSyncRole.HUB)

        assertEquals(HomeLanSyncRole.HUB, settings.homeLanSyncRole)
        assertTrue(service.status.value.hubListening)
        assertEquals(1, hubStarts)
        assertEquals(emptyList(), autostartCalls)
        assertEquals("kainos-pair:3?fp=${"aa".repeat(32)}&id=pc&host=192.168.1.20&port=43824&name=Kainos%20on%20studio",
            service.pairingLink())
    }

    @Test
    fun aDifferentHubOwnerBlocksTheRoleChange() = runTest {
        val service = service(backgroundScope, requireOwnership = { error(HUB_ROLE_CHANGE_BLOCKED) })
        service.hydrateFromSettings(settings)
        val blocked = assertFailsWith<IllegalStateException> { service.setRole(HomeLanSyncRole.CLIENT) }
        assertEquals(HUB_ROLE_CHANGE_BLOCKED, blocked.message)
        assertEquals(HomeLanSyncRole.AUTO, settings.homeLanSyncRole)
        assertEquals(HomeLanSyncRole.AUTO, service.status.value.role)
        assertTrue(autostartCalls.isEmpty())
    }

    @Test
    fun aHeadlessHubObservesAChangeInPersistedRole() = runTest {
        val watching = async { awaitHubOnlyClientRole(pollMs = 100) { settings.homeLanSyncRole } }
        runCurrent()
        assertFalse(watching.isCompleted)
        settings = settings.copy(homeLanSyncRole = HomeLanSyncRole.CLIENT)
        advanceTimeBy(101)
        watching.await()
    }

    @Test
    fun enablingAutostartAndSwitchingToClientCannotInterleave() = runTest {
        unitEnabled = false
        settings = settings.copy(homeLanSyncHubAutostart = false)
        val savingAutostart = CompletableDeferred<Unit>()
        val allowSave = CompletableDeferred<Unit>()
        val service = service(backgroundScope, beforeSave = {
            if (it.homeLanSyncHubAutostart) {
                savingAutostart.complete(Unit)
                allowSave.await()
            }
        })
        service.hydrateFromSettings(settings)

        val enabling = async { service.setHubAutostartEnabled(true) }
        savingAutostart.await()
        val switching = async { service.setRole(HomeLanSyncRole.CLIENT) }
        runCurrent()
        assertFalse(switching.isCompleted)
        assertEquals(HomeLanSyncRole.AUTO, settings.homeLanSyncRole)
        assertEquals(listOf(true), autostartCalls)

        allowSave.complete(Unit)
        enabling.await().getOrThrow()
        switching.await()
        assertEquals(HomeLanSyncRole.CLIENT, settings.homeLanSyncRole)
        assertFalse(settings.homeLanSyncHubAutostart)
        assertEquals(listOf(true, false), autostartCalls)
        assertTrue(service.setHubAutostartEnabled(true).isFailure)
    }

    @Test
    fun aPhoneCannotChooseARole() = runTest {
        val service = service(backgroundScope, isDesktop = false)
        service.hydrateFromSettings(settings)
        assertFailsWith<IllegalArgumentException> { service.setRole(HomeLanSyncRole.HUB) }
    }
}
