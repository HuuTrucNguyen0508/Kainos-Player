package com.universalmusic.player.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidVaultTombstonesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun truncatedStateFileIsKeptAsideAndNewTombstonesSaveAtomically(): Unit = runBlocking {
        val dir = context.filesDir
        val state = File(dir, "vault-sync-state.json").apply { writeText("""{"tombstones":[{"rel""") }
        val store = AndroidHomeLanVaultStore(context, { null })
        assertEquals(emptyList<VaultTombstone>(), store.loadTombstones())
        val tomb = VaultTombstone("gone.flac", deletedAtMs = 5, deviceId = "phone", revision = 5)
        store.saveTombstones(listOf(tomb))
        val aside = dir.listFiles().orEmpty().singleOrNull { it.name.startsWith("vault-sync-state.json.corrupt-") }
        assertNotNull("corrupt state file was overwritten", aside)
        assertEquals("""{"tombstones":[{"rel""", aside!!.readText())
        assertEquals(listOf(tomb), store.loadTombstones())
        assertEquals(emptyList<String>(), dir.list().orEmpty().filter { it.endsWith(".tmp") })
        state.delete()
    }
}
