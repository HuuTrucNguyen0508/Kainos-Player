package com.universalmusic.player.platform

import android.content.Context
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private fun CarItem.mediaItem() = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIsBrowsable(!playable)
            .setIsPlayable(playable)
            .setMediaType(if (playable) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build(),
    )
    .build()

private val root = CarItem("kainos:root", "Kainos Player", null, false).mediaItem()

// Media3 passes this exact object to the player after onSetMediaItems, for both prepare and play.
internal val carSelection = MediaItem.Builder().setMediaId("kainos:selection").build()

internal open class CarLibraryCallback(
    private val context: Context,
    private val library: CarLibrary?,
) : MediaLibrarySession.Callback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var pendingSelection: ListenableFuture<MediaItemsWithStartPosition>? = null

    fun close() = scope.cancel()

    // Media3 also represents System UI with our own notification controller.
    private fun MediaSession.isEngine(controller: ControllerInfo) =
        controller.uid == Process.myUid() && !isMediaNotificationController(controller)

    private fun MediaSession.canBrowse(controller: ControllerInfo): Boolean {
        if (isMediaNotificationController(controller)) return false
        if (controller.uid == Process.myUid() || controller.isTrusted) return true
        if (!isAutoCompanionController(controller) && !isAutomotiveController(controller)) return false
        return context.packageManager.getPackagesForUid(controller.uid)?.contains(controller.packageName) == true
    }

    override fun onConnect(session: MediaSession, controller: ControllerInfo): ConnectionResult {
        val browse = session.canBrowse(controller)
        // Old platform transport controls can arrive without a caller UID.
        val platform = controller.controllerVersion == ControllerInfo.LEGACY_CONTROLLER_VERSION
        if (!browse && controller.uid != Process.myUid() && !platform) {
            return ConnectionResult.reject()
        }
        val commands = if (browse) {
            ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .remove(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH)
                .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT)
                .build()
        } else {
            ConnectionResult.DEFAULT_SESSION_COMMANDS
        }
        val player = ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
        if (!session.isEngine(controller)) player.remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
        if (!browse && !session.isMediaNotificationController(controller)) player.remove(Player.COMMAND_SET_MEDIA_ITEM)
        return ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(commands)
            .setAvailablePlayerCommands(player.build())
            .build()
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
        when {
            !session.canBrowse(browser) -> LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
            params?.isRecent == true -> LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED)
            else -> LibraryResult.ofItem(root, null)
        },
    )

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        if (!session.canBrowse(browser)) {
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
        }
        if (mediaId == root.mediaId) return Futures.immediateFuture(LibraryResult.ofItem(root, null))
        return request {
            val item = library?.item(mediaId) ?: return@request LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            LibraryResult.ofItem(item.mediaItem(), null)
        }
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (!session.canBrowse(browser)) {
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
        }
        if (page < 0 || pageSize <= 0) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        return request {
            val children = library?.children(parentId) ?: return@request LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            val start = (page.toLong() * pageSize).coerceAtMost(children.size.toLong()).toInt()
            val end = start + minOf(pageSize, children.size - start)
            LibraryResult.ofItemList(children.subList(start, end).map { it.mediaItem() }, params)
        }
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> {
        if (!mediaSession.isEngine(controller)) {
            return Futures.immediateFailedFuture(UnsupportedOperationException())
        }
        return super.onAddMediaItems(mediaSession, controller, mediaItems)
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        if (mediaSession.isEngine(controller) && mediaItems.all { it.localConfiguration != null }) {
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }
        val item = mediaItems.singleOrNull()
        if (!mediaSession.canBrowse(controller) || item == null ||
            item.localConfiguration != null || item.requestMetadata.mediaUri != null
        ) {
            return Futures.immediateFailedFuture(UnsupportedOperationException())
        }
        val query = item.requestMetadata.searchQuery
        val byId = query == null && item.mediaId.isNotBlank()
        val byVoice = !query.isNullOrBlank() && item.mediaId == MediaItem.DEFAULT_MEDIA_ID
        if (!byId && !byVoice) {
            return Futures.immediateFailedFuture(UnsupportedOperationException())
        }
        // Legacy controllers can issue another selection while a folder lookup is still running.
        pendingSelection?.cancel(false)
        return request {
            val selected = if (query == null) library?.selectPaused(item.mediaId) else library?.selectSearchPaused(query)
            if (selected != true) throw UnsupportedOperationException()
            MediaItemsWithStartPosition(listOf(carSelection), C.INDEX_UNSET, C.TIME_UNSET)
        }.also { pendingSelection = it }
    }

    private fun <T> request(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        val job = scope.launch {
            try {
                future.set(withTimeout(10_000) { block() })
            } catch (e: CancellationException) {
                future.cancel(false)
            } catch (e: Exception) {
                future.setException(e)
            }
        }
        job.invokeOnCompletion { if (it != null) future.cancel(false) }
        future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return future
    }
}
