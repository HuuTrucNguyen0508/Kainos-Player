package com.universalmusic.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.universalmusic.player.data.library.LibraryRepository
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.PlayerSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class WidgetAction {
    PLAY, PAUSE, PREVIOUS, NEXT, HEART, UNHEART;

    fun pending(context: Context, entry: String): PendingIntent {
        // Extras don't distinguish PendingIntents. A delayed tap must retain its original entry.
        val intent = Intent(context, PlayerWidgetActionReceiver::class.java)
            .setAction(name)
            .setData(Uri.fromParts("kainos-widget", entry, null))
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}

internal val NowPlayingState.widgetEntry: String?
    get() = queueItemId?.let { id -> track?.let { "$id\n${it.canonicalId}" } }

class PlayerWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = WidgetAction.entries.firstOrNull { it.name == intent.action } ?: return
        val entry = intent.data?.takeIf { it.scheme == "kainos-widget" }?.schemeSpecificPart ?: return
        val app = context.applicationContext as KainosApplication
        runWidgetBroadcast(Dispatchers.Main.immediate) {
            val container = app.container
            performWidgetAction(action, entry, container.ready, container.player, container.library)
        }
    }
}

internal suspend fun performWidgetAction(
    action: WidgetAction,
    entry: String,
    ready: StateFlow<Boolean>,
    player: PlayerSession,
    library: LibraryRepository,
) {
    ready.first { it }
    val now = player.nowPlaying.value
    val track = now.track ?: return
    if (now.widgetEntry != entry) return
    when (action) {
        WidgetAction.PLAY -> player.playTransport()
        WidgetAction.PAUSE -> player.pauseTransport()
        WidgetAction.PREVIOUS -> if (now.isPlaying) player.skipToPrevious() else return
        WidgetAction.NEXT -> if (now.isPlaying && player.canSkipNext()) player.skipToNext() else return
        WidgetAction.HEART, WidgetAction.UNHEART -> {
            if (library.isFavorite(track.canonicalId) == (action == WidgetAction.HEART)) return
            player.syncFavorite(track.canonicalId, library.toggleFavorite(track))
            withContext(Dispatchers.IO) { library.flush() }
            return
        }
    }
    // A cold play only posts work. Keep the receiver alive through resolution and engine start.
    if (action != WidgetAction.PAUSE) player.nowPlaying.first { it.isPlaying || it.error != null }
}

internal fun BroadcastReceiver.runWidgetBroadcast(
    dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    block: suspend () -> Unit,
) {
    val result = goAsync()
    CoroutineScope(dispatcher).launch {
        try {
            withTimeoutOrNull(8_000) { block() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("PlayerWidget", "Could not complete widget update", error)
        } finally {
            result?.finish()
        }
    }
}
