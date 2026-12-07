package com.universalmusic.player.data.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class VaultHeadKeyTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val entry = VaultFileEntry("track.flac", 100, 1, contentKey = "lc1:tail", headKey = "vh1:a")

    @Test
    fun sameSizeRetagConflictsWhenBothSidesSendHeadKeys() {
        val retagged = entry.copy(headKey = "vh1:b", mtimeMs = 2)
        assertFalse(sameContent(entry, retagged))
        assertTrue(sameContent(entry, entry.copy(mtimeMs = 2)))
        val plan = planVaultUnion(VaultIndexDocument("a", listOf(entry)), VaultIndexDocument("b", listOf(retagged)))
        assertEquals(listOf("track.flac"), plan.conflicts.map { it.relPath })
    }

    @Test
    fun peerWithoutHeadKeyKeepsTheTailAndSizeRule() {
        assertTrue(sameContent(entry, entry.copy(headKey = null)))
        assertTrue(sameContent(entry.copy(headKey = null), entry.copy(headKey = "vh1:b")))
        assertFalse(sameContent(entry, entry.copy(headKey = null, contentKey = "lc1:other")))
        assertFalse(sameContent(entry, entry.copy(headKey = null, sizeBytes = 200)))
    }

    @Test
    fun oldPayloadsDecodeAndOldPeersIgnoreTheNewField() {
        val old = """{"relPath":"track.flac","sizeBytes":100,"mtimeMs":1,"contentHash":"","contentKey":"lc1:tail"}"""
        val decoded = json.decodeFromString<VaultFileEntry>(old)
        assertNull(decoded.headKey)
        assertEquals(decoded, json.decodeFromString(json.encodeToString(decoded)))
        assertEquals(entry, json.decodeFromString(json.encodeToString(entry)))
        val seenByOldPeer = json.decodeFromString<OldVaultFileEntry>(json.encodeToString(entry))
        assertEquals(OldVaultFileEntry("track.flac", 100, 1, "", "lc1:tail"), seenByOldPeer)
    }

    @Test
    fun v1DowngradeDropsHeadKeys() {
        assertNull(VaultIndexDocument("a", listOf(entry)).forV1Sync().entries.single().headKey)
    }

    /** VaultFileEntry as released before vh1. */
    @Serializable
    private data class OldVaultFileEntry(
        val relPath: String,
        val sizeBytes: Long,
        val mtimeMs: Long,
        val contentHash: String = "",
        val contentKey: String? = null,
    )
}
