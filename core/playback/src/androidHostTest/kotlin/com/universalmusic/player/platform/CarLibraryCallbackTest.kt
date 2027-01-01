package com.universalmusic.player.platform

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.domain.playback.StationEngine
import com.universalmusic.player.domain.playback.song
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarLibraryCallbackTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val exo = ExoPlayer.Builder(context).build()
    private val player = KainosForwardingPlayer(exo, LevellingAudioProcessor())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine = StationEngine()
    private val playback = PlayerSession(engine, DefaultSourceResolver(), scope, confineTo = Dispatchers.Main.immediate)
    private val rows = listOf(
        CarItem("folder", "Albums", null, false),
        CarItem("issued", "Chosen song", "Artist", true),
    )
    private var cancelled = 0
    private val callback = CarLibraryCallback(context, object : CarLibrary {
        override suspend fun children(parentId: String) = rows.takeIf { parentId == "kainos:root" }
        override suspend fun item(id: String): CarItem? {
            if (id == "slow") {
                try {
                    awaitCancellation()
                } finally {
                    cancelled++
                }
            }
            return rows.find { it.id == id }
        }

        override suspend fun selectSearchPaused(query: String): Boolean = query == "chosen" && selectPaused("issued")

        override suspend fun selectPaused(id: String): Boolean {
            if (id == "slow") item(id)
            if (id != "issued") return false
            playback.loadPaused(listOf(song("Chosen song")))
            return true
        }
    })
    private val session = MediaLibrarySession.Builder(context, player, callback).build()
    private val own = controller(context.packageName, Process.myUid())
    private val trusted = controller("trusted", Process.myUid() + 1, trusted = true)
    private val untrusted = controller("com.google.android.projection.gearhead", Process.myUid() + 2)
    private val main = shadowOf(Looper.getMainLooper())
    private val selection = MediaItem.Builder().setMediaId("issued").build()

    init {
        AndroidMediaControls.bind(playback, scope) { false }
    }

    private fun controller(name: String, uid: Int, trusted: Boolean = false) =
        ControllerInfo.createTestOnlyControllerInfo(name, 123, uid, 1, 1, trusted, Bundle.EMPTY)

    @After fun release() {
        AndroidMediaControls.unbind()
        scope.cancel()
        callback.close()
        session.release()
        exo.release()
    }

    private fun <T> ListenableFuture<T>.result(): T {
        main.idle()
        return get(1, TimeUnit.SECONDS)
    }

    @Test fun rootIsImmediateAndBrowsableAndNeverAdvertisesRecentsOrSearch() {
        val root = callback.onGetLibraryRoot(session, trusted, null)
        assertTrue(root.isDone)
        assertEquals("kainos:root", root.get().value!!.mediaId)
        assertEquals(true, root.get().value!!.mediaMetadata.isBrowsable)
        assertEquals(false, root.get().value!!.mediaMetadata.isPlayable)
        val recent = LibraryParams.Builder().setRecent(true).build()
        assertEquals(SessionError.ERROR_NOT_SUPPORTED, callback.onGetLibraryRoot(session, trusted, recent).get().resultCode)
        assertFalse(callback.onConnect(session, trusted).availableSessionCommands.contains(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH))
    }

    @Test fun pageBoundariesAndUnknownItemsAreDistinct() {
        fun page(number: Int, size: Int) = callback.onGetChildren(session, trusted, "kainos:root", number, size, null).result().value!!
        assertEquals(rows.map { it.id }, page(0, Int.MAX_VALUE).map { it.mediaId })
        val track = page(1, 1).single()
        assertEquals("issued", track.mediaId)
        assertEquals("Chosen song", track.mediaMetadata.title)
        assertEquals("Artist", track.mediaMetadata.subtitle)
        assertEquals(true, track.mediaMetadata.isPlayable)
        assertEquals(false, track.mediaMetadata.isBrowsable)
        assertNull(track.localConfiguration)
        assertEquals(track, callback.onGetItem(session, own, "issued").result().value)
        assertTrue(page(Int.MAX_VALUE, Int.MAX_VALUE).isEmpty())
        assertEquals(SessionError.ERROR_BAD_VALUE, callback.onGetItem(session, trusted, "unknown").result().resultCode)
        assertEquals(SessionError.ERROR_BAD_VALUE, callback.onGetChildren(session, trusted, "unknown", 0, 1, null).result().resultCode)
    }

    @Test fun autoPackageNameAloneDoesNotGrantAccessAndOrdinaryTransportSurvives() {
        assertFalse(callback.onConnect(session, untrusted).isAccepted)
        val legacy = ControllerInfo.createTestOnlyControllerInfo("android.media.session.MediaController", -1, -1, 0, 0, false, Bundle.EMPTY)
        val connection = callback.onConnect(session, legacy)
        assertTrue(connection.isAccepted)
        assertTrue(connection.availablePlayerCommands.contains(Player.COMMAND_PLAY_PAUSE))
        assertFalse(connection.availablePlayerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertFalse(connection.availableSessionCommands.contains(SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT))
        assertEquals(SessionError.ERROR_PERMISSION_DENIED, callback.onGetLibraryRoot(session, untrusted, null).get().resultCode)
        assertEquals(SessionError.ERROR_PERMISSION_DENIED, callback.onGetItem(session, untrusted, "issued").get().resultCode)
        assertEquals(SessionError.ERROR_PERMISSION_DENIED, callback.onGetChildren(session, untrusted, "kainos:root", 0, 1, null).get().resultCode)
        assertThrows(ExecutionException::class.java) { set(untrusted, selection).result() }
    }

    @Test fun autoCompanionWithMatchingUidCanBrowseAndSelect() {
        val auto = controller("com.google.android.projection.gearhead", Process.myUid() + 3)
        shadowOf(context.packageManager).setPackagesForUid(auto.uid, auto.packageName)
        val connection = callback.onConnect(session, auto)
        assertTrue(connection.isAccepted)
        assertTrue(connection.availablePlayerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertTrue(connection.availableSessionCommands.contains(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN))
        assertEquals("kainos:root", callback.onGetLibraryRoot(session, auto, null).get().value!!.mediaId)
        set(auto, selection).result()
        assertEquals("Chosen song", playback.nowPlaying.value.track?.title)
        assertEquals(0, engine.starts)
    }

    private fun set(controller: ControllerInfo, vararg items: MediaItem) =
        callback.onSetMediaItems(session, controller, items.toList(), C.INDEX_UNSET, C.TIME_UNSET)

    @Test fun aNewSelectionCancelsASlowerPickWithoutCancellingBrowsing() {
        val browse = callback.onGetItem(session, trusted, "slow")
        val slow = set(trusted, MediaItem.Builder().setMediaId("slow").build())
        main.idle()
        set(trusted, selection).result()
        assertTrue(slow.isCancelled)
        assertFalse(browse.isDone)
        assertEquals(1, cancelled)
        assertEquals("Chosen song", playback.nowPlaying.value.track?.title)
        browse.cancel(false)
    }

    @Test fun evenTrustedBrowsersCannotSupplyUrisAmbiguousSearchOrQueueEdits() {
        val commands = callback.onConnect(session, trusted).availablePlayerCommands
        assertTrue(commands.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertFalse(commands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        val uri = Uri.parse("content://private/track")
        val mediaUri = MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()
        val search = MediaItem.RequestMetadata.Builder().setSearchQuery("chosen").build()
        val injected = selection.buildUpon().setUri(uri).build()
        for (request in listOf(
            set(trusted, injected),
            set(trusted, selection.buildUpon().setRequestMetadata(mediaUri).build()),
            set(trusted, selection.buildUpon().setRequestMetadata(search).build()),
            set(trusted, selection, selection),
            set(trusted, MediaItem.Builder().setMediaId("expired").build()),
            callback.onAddMediaItems(session, trusted, listOf(injected)),
        )) assertThrows(ExecutionException::class.java) { request.result() }
        assertNull(playback.nowPlaying.value.track)
    }

    @Test fun voiceRequestNeedsATrustedCallerAndAnOfflineMatchBeforePlay() {
        fun voice(query: String) = MediaItem.Builder()
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
            .build()
        assertThrows(ExecutionException::class.java) { set(untrusted, voice("chosen")).result() }
        assertThrows(ExecutionException::class.java) { set(trusted, voice("unknown")).result() }
        assertNull(playback.nowPlaying.value.track)
        player.setMediaItems(set(trusted, voice("chosen")).result().mediaItems, true)
        player.prepare()
        assertEquals("Chosen song", playback.nowPlaying.value.track?.title)
        assertEquals(0, engine.starts)
        player.play()
        main.idle()
        assertEquals(1, engine.starts)
    }

    @Test fun browserCanPrepareAnIssuedItemAndPlayItLater() {
        val browser = MediaBrowser.Builder(context, session.token).buildAsync().result()
        try {
            val root = browser.getLibraryRoot(null).result().value!!
            val chosen = browser.getChildren(root.mediaId, 0, 2, null).result().value!!.last()
            browser.setMediaItem(chosen)
            browser.prepare()
            main.idle()
            assertEquals("Chosen song", playback.nowPlaying.value.track?.title)
            assertEquals(0, engine.starts)
            assertEquals(0, exo.mediaItemCount)
            browser.play()
            main.idle()
            assertEquals(1, engine.starts)
            assertFalse(exo.playWhenReady)
        } finally {
            browser.release()
        }
    }

    @Test fun prepareKeepsRetainedAudioIdleAndPlayStartsTheSelection() {
        exo.setMediaItem(MediaItem.fromUri("content://music/old.flac"))
        val chosen = set(trusted, selection).result()
        assertNull(chosen.mediaItems.single().localConfiguration)
        player.setMediaItems(chosen.mediaItems, true)
        player.prepare()
        assertEquals(Player.STATE_IDLE, exo.playbackState)
        assertEquals("Chosen song", playback.nowPlaying.value.track?.title)
        assertEquals(0, engine.starts)
        player.play()
        main.idle()
        assertEquals(1, engine.starts)
        assertFalse(exo.playWhenReady)
        assertEquals("content://music/old.flac", exo.currentMediaItem!!.localConfiguration!!.uri.toString())
    }

    @Test fun playAfterSpotifySilenceRoutesToTheSessionAndEngineCanThenStageGaplessAudio() {
        exo.setMediaItem(MediaItem.fromUri("file:///kainos-session-silence.wav"))
        player.setMediaItems(set(trusted, selection).result().mediaItems, true)
        player.playWhenReady = true
        main.idle()
        assertEquals(1, engine.starts)
        assertFalse(exo.playWhenReady)

        assertTrue(callback.onConnect(session, own).availablePlayerCommands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        val url = "content://music/new.flac"
        player.expectTransitionMedia(url)
        player.setMediaItems(set(own, MediaItem.fromUri(url)).result().mediaItems, true)
        player.prepare()
        player.play()
        val next = MediaItem.fromUri("content://music/next.flac")
        player.addMediaItems(callback.onAddMediaItems(session, own, listOf(next)).result())
        assertTrue(exo.playWhenReady)
        assertEquals(2, exo.mediaItemCount)
        assertEquals(next, exo.getMediaItemAt(1))
    }

    @Test fun cancellationTimeoutAndServiceShutdownStopPendingLookups() {
        fun pending() = callback.onGetItem(session, trusted, "slow").also { main.idle() }
        pending().cancel(false)
        main.idle()
        assertEquals(1, cancelled)
        val timed = pending()
        main.idleFor(11, TimeUnit.SECONDS)
        assertTrue(timed.isDone)
        assertEquals(2, cancelled)
        val last = pending()
        callback.close()
        main.idle()
        assertTrue(last.isCancelled)
        assertEquals(3, cancelled)
    }
}
