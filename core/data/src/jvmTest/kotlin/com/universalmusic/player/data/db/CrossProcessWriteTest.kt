package com.universalmusic.player.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.universalmusic.player.platform.kainosSqliteProperties
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The GUI and the `--hub-only` process each open kainos.db. A write that reads before it writes
 * must wait for the other connection, not fail with SQLITE_BUSY (the busy handler never runs
 * when a deferred transaction upgrades from read to write).
 */
class CrossProcessWriteTest {
    /** The other connection commits first: without a lock up front this is SQLITE_BUSY_SNAPSHOT. */
    @Test
    fun aReadThenWriteSurvivesAnotherConnectionCommitting() = race(guiHoldsLockOpen = false)

    /** The other connection is still inside its write: without a lock up front this is SQLITE_BUSY. */
    @Test
    fun aReadThenWriteSurvivesAnotherConnectionWriting() = race(guiHoldsLockOpen = true)

    private fun race(guiHoldsLockOpen: Boolean) = runBlocking {
        val directory = Files.createTempDirectory("cross-process-write")
        val url = "jdbc:sqlite:${directory.resolve("kainos.db")}"
        val guiDriver = JdbcSqliteDriver(url, kainosSqliteProperties(), KainosDatabase.Schema)
        val hubDriver = JdbcSqliteDriver(url, kainosSqliteProperties())
        try {
            val gui = KainosStorage({ guiDriver }, clock = { 0 })
            val hub = KainosStorage({ hubDriver }, clock = { 0 })
            gui.read { }
            hub.read { }
            val hubHasRead = CountDownLatch(1)
            val guiWrote = CountDownLatch(1)
            val hubDone = CountDownLatch(1)
            val hubWrite = async(Dispatchers.Default) {
                try {
                    hub.write { db ->
                        db.storageMetaQueries.isDone("hub").executeAsOne()
                        hubHasRead.countDown()
                        // With the write lock taken up front the GUI cannot write yet, so this times out.
                        guiWrote.await(1, TimeUnit.SECONDS)
                        db.storageMetaQueries.markDone("hub", 1)
                    }
                } finally {
                    hubDone.countDown()
                }
            }
            hubHasRead.await(5, TimeUnit.SECONDS)
            val guiWrite = async(Dispatchers.Default) {
                gui.write { db ->
                    db.storageMetaQueries.markDone("gui", 2)
                    if (guiHoldsLockOpen) {
                        guiWrote.countDown()
                        hubDone.await(2, TimeUnit.SECONDS)
                    }
                }
                guiWrote.countDown()
            }
            withTimeout(10_000) {
                hubWrite.await()
                guiWrite.await()
            }
            assertTrue(gui.read { it.storageMetaQueries.isDone("hub").executeAsOne() })
            assertTrue(hub.read { it.storageMetaQueries.isDone("gui").executeAsOne() })
        } finally {
            guiDriver.close()
            hubDriver.close()
            directory.toFile().deleteRecursively()
        }
    }
}
