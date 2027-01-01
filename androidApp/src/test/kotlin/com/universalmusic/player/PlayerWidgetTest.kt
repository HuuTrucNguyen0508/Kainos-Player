package com.universalmusic.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.universalmusic.player.app.appContainer
import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.data.session.toSessionSnapshot
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.QueueItem
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineState
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlaybackEngine
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.platform.AndroidPlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerWidgetTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val song = Track(
        "local:song", "Song with a long title", listOf(ArtistRef("artist", "Artist")),
        durationMs = 100_000,
        sources = listOf(PlaybackSource(ProviderId.LOCAL, "song", isPlayable = true, handle = PlaybackHandle.Url("file:///song"))),
    )
    private val now = NowPlayingState(song, "entry", isPlaying = true, positionMs = 42_000, favorite = true)

    @Test @Config(sdk = [26, 35], qualifiers = "mdpi")
    fun bothLayoutsInflateAtMinimumSizeAndReapplyPausedOrEmpty() {
        for (album in listOf(false, true)) {
            val state = now.widgetSnapshot().copy(canNext = true)
            val root = playerWidgetViews(context, state, album).apply(context, FrameLayout(context))
            fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
            root.measure(exact(if (album) 248 else 260), exact(if (album) 196 else 56))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            assertEquals(song.title, root.findViewById<TextView>(R.id.widget_title).text.toString())
            assertEquals("Artist", root.findViewById<TextView>(R.id.widget_artist).text.toString())
            val transport = root.findViewById<View>(R.id.widget_transport)
            assertEquals("Pause", transport.contentDescription)
            assertTrue(transport.isEnabled)
            assertTrue(transport.width >= 48 && transport.height >= 48)
            assertTrue(root.findViewById<View>(R.id.widget_next).isEnabled)
            if (album) {
                val heart = root.findViewById<View>(R.id.widget_heart)
                assertEquals("Remove from favorites", heart.contentDescription)
                assertTrue(heart.width >= 48 && heart.height >= 48)
                assertEquals(40, root.findViewById<ProgressBar>(R.id.widget_progress).progress)
            }
            playerWidgetViews(context, state.copy(playing = false, canNext = false), album).reapply(context, root)
            assertEquals("Play", transport.contentDescription)
            assertFalse(root.findViewById<View>(R.id.widget_previous).isEnabled)
            assertFalse(root.findViewById<View>(R.id.widget_next).isEnabled)
            playerWidgetViews(context, WidgetSnapshot(), album).reapply(context, root)
            assertFalse(transport.isEnabled)
            assertEquals("Choose a song in Kainos", root.findViewById<TextView>(R.id.widget_artist).text.toString())
        }
    }

    @Test @Config(qualifiers = "night")
    fun coverAndActionsAreImmutableExplicitAndBoundToTheDisplayedEntry() {
        val state = now.widgetSnapshot().copy(canNext = true)
        val root = playerWidgetViews(context, state, true).apply(context, FrameLayout(context))
        val tag = context.resources.getIdentifier("pending_intent_tag", "id", "android")
        fun click(id: Int) = root.findViewById<View>(id).getTag(tag) as PendingIntent
        val open = shadowOf(click(R.id.widget_cover))
        assertTrue(open.isImmutable)
        assertEquals(ComponentName(context, MainActivity::class.java), open.savedIntent.component)
        assertTrue(open.savedIntent.getBooleanExtra(AndroidPlaybackService.EXTRA_OPEN_NOW_PLAYING, false))
        for ((id, action) in mapOf(
            R.id.widget_transport to WidgetAction.PAUSE, R.id.widget_heart to WidgetAction.UNHEART,
            R.id.widget_next to WidgetAction.NEXT, R.id.widget_previous to WidgetAction.PREVIOUS,
        )) {
            val pending = click(id)
            val shadow = shadowOf(pending)
            assertTrue(shadow.isImmutable)
            assertEquals(ComponentName(context, PlayerWidgetActionReceiver::class.java), shadow.savedIntent.component)
            assertEquals(action.name, shadow.savedIntent.action)
            assertEquals(state.entry, shadow.savedIntent.data?.schemeSpecificPart)
            assertNotEquals(pending, action.pending(context, "another"))
        }
        assertFalse(context.packageManager.getReceiverInfo(ComponentName(context, PlayerWidgetActionReceiver::class.java), 0).exported)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cachedArtworkAndMetadataRestorePausedWithoutAccessToTheSource() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val state = now.widgetSnapshot().copy(cover = bitmap, canNext = true)
        WidgetCache(context).write(state)
        val restored = WidgetCache(context).read()
        assertEquals(state.copy(playing = false, canNext = false, cover = null), restored.copy(cover = null))
        assertEquals(Color.RED, restored.cover?.getPixel(10, 10))
        val manager = shadowOf(AppWidgetManager.getInstance(context))
        manager.addBoundWidget(7, AppWidgetProviderInfo().apply {
            provider = ComponentName(context, AlbumPlayerWidget::class.java)
            initialLayout = R.layout.widget_album
        })
        PlayerWidgets.refresh(context)
        val view = manager.getViewFor(7)
        assertTrue(runCatching { appContainer }.exceptionOrNull() is UninitializedPropertyAccessException)
        assertEquals(song.title, view.findViewById<TextView>(R.id.widget_title).text.toString())
        assertNotNull(view.findViewById<ImageView>(R.id.widget_cover).drawable)
        assertEquals("Play", view.findViewById<View>(R.id.widget_transport).contentDescription)
        WidgetCache(context).write(WidgetSnapshot())
        assertEquals(WidgetSnapshot(), WidgetCache(context).read())
    }

    @Test fun coldPlayWaitsForRestoreAndEngineStartAndStaleControlsDoNothing() = runTest {
        val engine = TestEngine()
        val player = PlayerSession(engine, DefaultSourceResolver { false }, backgroundScope)
        val ready = MutableStateFlow(false)
        val library = LibraryRepository()
        suspend fun tap(action: WidgetAction) =
            performWidgetAction(action, now.widgetEntry!!, ready, player, library)
        val play = launch { tap(WidgetAction.PLAY) }
        yield()
        assertFalse(play.isCompleted)
        val queue = PlaybackQueue(listOf(QueueItem("entry", song), QueueItem("another", song)))
        player.restorePaused(queue.toSessionSnapshot(42_000, 0L))
        ready.value = true
        assertEquals(0, engine.starts)
        tap(WidgetAction.PREVIOUS)
        tap(WidgetAction.NEXT)
        tap(WidgetAction.PAUSE)
        assertEquals("entry", player.nowPlaying.value.queueItemId)
        assertEquals(0, engine.starts)
        engine.started.await()
        assertFalse(play.isCompleted)
        engine.allowStart.complete(Unit)
        play.join()
        assertTrue(player.nowPlaying.value.isPlaying)
        assertEquals(42_000L, engine.position)
        tap(WidgetAction.PLAY)
        assertEquals(1, engine.starts)
        tap(WidgetAction.HEART)
        tap(WidgetAction.HEART)
        assertTrue(library.isFavorite(song.canonicalId))
        tap(WidgetAction.NEXT)
        assertEquals("another", player.nowPlaying.value.queueItemId)
        tap(WidgetAction.UNHEART)
        tap(WidgetAction.PAUSE)
        assertTrue(library.isFavorite(song.canonicalId))
        assertTrue(player.nowPlaying.value.isPlaying)
        assertEquals(2, engine.starts)
        val current = player.nowPlaying.value.widgetEntry!!
        performWidgetAction(WidgetAction.PAUSE, current, ready, player, library)
        performWidgetAction(WidgetAction.PAUSE, current, ready, player, library)
        assertFalse(player.nowPlaying.value.isPlaying)
        assertEquals(2, engine.starts)
    }

    private class TestEngine : PlaybackEngine {
        override val state = MutableStateFlow(EngineState())
        val started = CompletableDeferred<Unit>()
        val allowStart = CompletableDeferred<Unit>()
        var starts = 0
        var position = 0L
        override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
            starts++
            started.complete(Unit)
            allowStart.await()
            position = (handle as PlaybackHandle.Url).startPositionMs
            state.value = EngineState(EngineStatus.PLAYING, position, playGeneration = playGeneration)
        }
        override fun pause() { state.value = state.value.copy(status = EngineStatus.PAUSED) }
        override fun resume() { state.value = state.value.copy(status = EngineStatus.PLAYING) }
        override fun seekTo(positionMs: Long) { position = positionMs }
        override fun stop() { state.value = EngineState() }
        override fun setVolume(volume: Float) = Unit
    }
}
