package com.universalmusic.player.data.history

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val DAY = 86_400_000L
private const val NOW = 20_000 * DAY

class SmartMixFeedThreadTest {
    /** The app's scope runs on the UI thread, so a build that stayed there would freeze Home. */
    @Test
    fun mixesBuildOffTheThreadThatCollectsThem() = runBlocking {
        val ui = Executors.newSingleThreadExecutor { Thread(it, "fake-ui") }
        val uiDispatcher = ui.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + uiDispatcher)
        val files = listOf("Ada", "Bram", "Cleo").flatMap { artist -> List(6) { mixFile(artist, it) } }
        val listens = (1..2).flatMap { daysAgo ->
            files.mapIndexed { i, track -> Listen(track.canonicalId, NOW - daysAgo * DAY + i * 240_000L, 200_000, true) }
        }
        val buildThread = AtomicReference<String>()
        try {
            val feed = SmartMixFeed(
                local = MutableStateFlow(files),
                favorites = MutableStateFlow(emptySet()),
                remembered = MutableStateFlow(emptyList()),
                liked = MutableStateFlow(emptyList()),
                history = MutableStateFlow(PlayHistory.EMPTY),
                readListens = { ListenLog(listens, files) },
                // Read once per build, inside the build.
                clock = { buildThread.compareAndSet(null, Thread.currentThread().name); NOW },
                scope = scope,
                day = flowOf(NOW / DAY),
            )

            withTimeout(10_000) { feed.mixes.first { !it.isNullOrEmpty() } }

            val name = checkNotNull(buildThread.get())
            assertNotEquals("fake-ui", name)
            assertTrue(name.startsWith("DefaultDispatcher-worker"), name)
        } finally {
            scope.cancel()
            uiDispatcher.close()
        }
    }
}
