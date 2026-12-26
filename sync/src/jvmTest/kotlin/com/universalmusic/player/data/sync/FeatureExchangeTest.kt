package com.universalmusic.player.data.sync

import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.playlist.KainosPlaylistRepository
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.platform.HomeLanHubConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a sync exchanges track analyses, and what a failed exchange costs. */
class FeatureExchangeTest {
    private class Port(private val name: String) : FeatureSyncPort {
        val calls = mutableListOf<String>()
        override fun export(deviceId: String) = FeatureSyncDocument(name).also { calls += "export" }
        override suspend fun import(remote: FeatureSyncDocument): Int = 3.also { calls += "import ${remote.deviceId}" }
    }

    private var settings = AppSettings(
        homeLanSyncEnabled = true,
        homeLanSyncDeviceId = "phone",
        homeLanSyncHub = PairedPeer("hub", "Kainos on pc", CertFingerprint.parse("0123456789abcdef".repeat(4))!!, "192.168.1.10", pairedAtMs = 1L),
    )
    private val hubConfigs = mutableListOf<HomeLanHubConfig>()

    private fun service(scope: CoroutineScope, role: HomeLanSyncRole, port: FeatureSyncPort?, answer: Result<FeatureSyncDocument?> = Result.success(null)): HomeLanSyncService {
        settings = settings.copy(homeLanSyncRole = role)
        return HomeLanSyncService(
            scope = scope,
            settings = { settings },
            updateSettings = { transform -> settings = transform(settings) },
            library = LibraryRepository(),
            playlists = KainosPlaylistRepository(),
            hubFactory = { hubConfigs += it; NoOpHomeLanSyncHub() },
            pairingClientFactory = noPairingClient(),
            identity = FixedDeviceIdentity("bb".repeat(32)),
            clientFactory = {
                object : HomeLanSyncClient by FakeVaultClient(ByteArray(0), VaultIndexDocument("hub", emptyList())) {
                    override suspend fun syncFeatures(local: FeatureSyncDocument): Result<FeatureSyncDocument?> = answer
                }
            },
            vaultStore = tempVaultStore().second,
            features = port,
            refreshLocalLibrary = {},
            configureHubAutostart = {},
            isDesktop = role == HomeLanSyncRole.HUB,
        ).also { it.hydrateFromSettings(settings) }
    }

    @Test
    fun aClientSendsItsOwnAndStoresTheHubs() = runTest {
        val port = Port("phone")
        val detail = service(this, HomeLanSyncRole.CLIENT, port, Result.success(FeatureSyncDocument("hub"))).syncNow().getOrThrow()
        assertEquals(listOf("export", "import hub"), port.calls)
        assertContains(detail, "track analysis: 3 received")
    }

    @Test
    fun anOldHubOrAFailedExchangeLeavesTheRestOfTheSyncStanding() = runTest {
        val port = Port("phone")
        assertContains(service(this, HomeLanSyncRole.CLIENT, port).syncNow().getOrThrow(), "track analysis skipped (peer too old)")
        val failed = service(this, HomeLanSyncRole.CLIENT, port, Result.failure(IllegalStateException("cut off"))).syncNow().getOrThrow()
        assertContains(failed, "track analysis failed: cut off")
        assertTrue(port.calls.none { it.startsWith("import") })
    }

    @Test
    fun theHubStoresWhatTheClientSentBeforeItAnswers() = runTest {
        val port = Port("hub")
        service(backgroundScope, HomeLanSyncRole.HUB, port).startHubIfNeeded()
        val answer = assertNotNull(hubConfigs.single().onFeatures)(FeatureSyncDocument("phone"))
        assertEquals("hub", answer.deviceId)
        assertEquals(listOf("import phone", "export"), port.calls)
        service(backgroundScope, HomeLanSyncRole.HUB, null).startHubIfNeeded()
        assertNull(hubConfigs.last().onFeatures, "without a port the route stays unanswered")
    }
}
