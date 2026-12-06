package com.universalmusic.player.data.sync

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class VaultIntegrityTest {
    private val tomb = VaultTombstone("gone.flac", deletedAtMs = 5, deviceId = "pc", revision = 5)

    @Test
    fun unreadableTombstonesAreKeptAsideNotOverwritten() = withDir { dir ->
        val state = File(dir, "vault-sync-state.json").apply { writeText("""{"tombstones":[{"relPath":"a.fl""") }
        val store = JvmHomeLanVaultStore({ null }, state.toPath())
        assertEquals(emptyList(), store.loadTombstones())
        store.saveTombstones(listOf(tomb))
        val aside = dir.listFiles().orEmpty().singleOrNull { it.name.startsWith("vault-sync-state.json.corrupt-") }
        assertNotNull(aside, "corrupt state file was overwritten: ${dir.list().orEmpty().toList()}")
        assertEquals("""{"tombstones":[{"relPath":"a.fl""", aside.readText())
        assertEquals(listOf(tomb), store.loadTombstones())
    }

    @Test
    fun headKeyIsNullWhenTheChannelSizeIsNotTheListedSize() = withDir { dir ->
        // A pipe fd from a SAF provider reports size 0; its key must not stand for the file.
        val file = File(dir, "song.flac").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
            assertNull(channel.readVaultHeadKey(expectedSize = 0))
            assertNotNull(channel.readVaultHeadKey(expectedSize = 10))
        }
    }

    @Test
    fun savingReplacesTheStateFileByRenameAndLeavesNoTempFiles() = withDir { dir ->
        val state = File(dir, "vault-sync-state.json")
        val store = JvmHomeLanVaultStore({ null }, state.toPath())
        store.saveTombstones(emptyList())
        val before = Files.readAttributes(state.toPath(), "unix:ino")["ino"]
        store.saveTombstones(listOf(tomb))
        // A new inode means the live file was never truncated in place.
        assertNotEquals(before, Files.readAttributes(state.toPath(), "unix:ino")["ino"])
        assertEquals(listOf("vault-sync-state.json"), dir.list().orEmpty().toList())
        assertEquals(listOf(tomb), store.loadTombstones())
    }

    @Test
    fun sameSizeRetagOfTheHeadIsAConflictNotUnchanged() = withDir { dir ->
        val audio = ByteArray(300 * 1024) { (it % 251).toByte() }
        val pc = File(dir, "pc").apply { mkdirs() }
        val phone = File(dir, "phone").apply { mkdirs() }
        File(pc, "song.flac").writeBytes(audio)
        // A tag editor rewrites the tag block inside existing padding: same size, same tail.
        File(phone, "song.flac").writeBytes(audio.copyOf().also { "TITLE=New".encodeToByteArray().copyInto(it, 42) })
        val local = JvmHomeLanVaultStore({ pc.path }, File(dir, "pc.json").toPath()).buildIndex("pc")
        val remote = JvmHomeLanVaultStore({ phone.path }, File(dir, "phone.json").toPath()).buildIndex("phone")
        assertEquals(local.entries.single().contentKey, remote.entries.single().contentKey)
        assertEquals(listOf("song.flac"), planVaultUnion(local, remote).conflicts.map { it.relPath })

        File(phone, "song.flac").writeBytes(audio)
        val same = JvmHomeLanVaultStore({ phone.path }, File(dir, "phone.json").toPath()).buildIndex("phone")
        assertEquals(emptyList(), planVaultUnion(local, same).conflicts)
    }

    private fun withDir(block: suspend (File) -> Unit) = runBlocking {
        val dir = createTempDirectory("vault-integrity").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
}
