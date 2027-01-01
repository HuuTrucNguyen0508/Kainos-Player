package com.universalmusic.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.util.Log
import android.widget.RemoteViews
import androidx.annotation.WorkerThread
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import com.universalmusic.player.ui.components.albumLightTint
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.platform.AndroidPlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

class CompactPlayerWidget : PlayerWidgetProvider()
class AlbumPlayerWidget : PlayerWidgetProvider()

abstract class PlayerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)
    override fun onDisabled(context: Context) = refresh(context)

    private fun refresh(context: Context) {
        val app = context.applicationContext
        runWidgetBroadcast(Dispatchers.IO) { PlayerWidgets.refresh(app) }
    }
}

internal object PlayerWidgets {
    private val installed = MutableStateFlow(false)
    private var latest: WidgetSnapshot? = null
    private var compact = intArrayOf()
    private var album = intArrayOf()

    @WorkerThread
    @Synchronized
    fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        compact = manager.getAppWidgetIds(ComponentName(context, CompactPlayerWidget::class.java))
        album = manager.getAppWidgetIds(ComponentName(context, AlbumPlayerWidget::class.java))
        installed.value = compact.isNotEmpty() || album.isNotEmpty()
        if (!installed.value) {
            latest = null
            return
        }
        val snapshot = latest ?: WidgetCache(context).read().also { latest = it }
        render(context, manager, snapshot)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(context: Context, container: AppContainer) {
        container.scope.launch(Dispatchers.IO) {
            refresh(context)
            container.ready.first { it }
            val player = container.player
            installed.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                val art = player.nowPlaying.map { it.track?.artwork?.url }.distinctUntilChanged()
                    .mapLatest { url -> url to url?.let { widgetCover(context, it) } }
                    .onStart { emit(null to null) }
                val display = player.nowPlaying.map {
                    it.widgetSnapshot() to it.track?.artwork?.url
                }.distinctUntilChanged()
                combine(display, art, player.queueState, player.station) { (snapshot, url), (loaded, cover), _, _ ->
                    snapshot.copy(
                        canNext = snapshot.playing && player.canSkipNext(),
                        cover = cover.takeIf { url == loaded },
                    )
                }
                    .distinctUntilChanged()
                    .collect { snapshot -> update(context, snapshot) }
            }
        }
    }

    @Synchronized
    private fun update(context: Context, snapshot: WidgetSnapshot) {
        if (!installed.value) return
        val old = latest
        val current = if (old?.entry == snapshot.entry && snapshot.cover == null) snapshot.copy(cover = old.cover) else snapshot
        if (current == old) return
        latest = current
        val manager = AppWidgetManager.getInstance(context)
        if (old?.copy(progress = current.progress) == current) {
            if (album.isNotEmpty()) {
                val progress = RemoteViews(context.packageName, R.layout.widget_album)
                progress.setProgressBar(R.id.widget_progress, 100, current.progress, false)
                manager.partiallyUpdateAppWidget(album, progress)
            }
            return
        }
        try {
            WidgetCache(context).write(current)
        } catch (error: Exception) {
            Log.w("PlayerWidget", "Could not cache player snapshot", error)
        }
        render(context, manager, current)
    }

    private fun render(context: Context, manager: AppWidgetManager, snapshot: WidgetSnapshot) {
        if (compact.isNotEmpty()) manager.updateAppWidget(compact, playerWidgetViews(context, snapshot, album = false))
        if (album.isNotEmpty()) manager.updateAppWidget(album, playerWidgetViews(context, snapshot, album = true))
    }
}

internal fun playerWidgetViews(context: Context, state: WidgetSnapshot, album: Boolean): RemoteViews {
    val layout = if (album) R.layout.widget_album else R.layout.widget_compact
    val views = RemoteViews(context.packageName, layout)
    val open = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java)
            .setAction("com.universalmusic.player.WIDGET_NOW_PLAYING")
            .putExtra(AndroidPlaybackService.EXTRA_OPEN_NOW_PLAYING, true),
        PendingIntent.FLAG_IMMUTABLE,
    )
    views.setOnClickPendingIntent(R.id.widget_root, open)
    views.setOnClickPendingIntent(R.id.widget_cover, open)
    views.setTextViewText(R.id.widget_title, state.title.ifBlank { context.getString(R.string.widget_player) })
    views.setTextViewText(R.id.widget_artist, when {
        state.entry.isEmpty() -> context.getString(R.string.widget_empty)
        state.failed -> context.getString(R.string.widget_error)
        state.buffering -> context.getString(R.string.widget_loading)
        else -> state.artist
    })
    if (state.cover != null) views.setImageViewBitmap(R.id.widget_cover, state.cover)
    else views.setImageViewResource(R.id.widget_cover, R.drawable.widget_note)
    val accent = context.getColor(R.color.widget_accent)
    val tint = state.cover?.let {
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        albumLightTint(BitmapPainter(it.asImageBitmap()), Color(accent), dark).toArgb()
    }
    views.setInt(R.id.widget_light, "setColorFilter", tint ?: accent)

    fun button(id: Int, action: WidgetAction, enabled: Boolean) {
        views.setOnClickPendingIntent(id, if (enabled) action.pending(context, state.entry) else null)
        views.setBoolean(id, "setEnabled", enabled)
        views.setInt(id, "setImageAlpha", if (enabled) 255 else 90)
    }

    val active = state.playing || state.buffering
    val hasSong = state.entry.isNotEmpty()
    views.setImageViewResource(R.id.widget_transport, if (active) R.drawable.widget_pause else R.drawable.widget_play)
    views.setContentDescription(R.id.widget_transport, context.getString(if (active) R.string.widget_pause else R.string.widget_play))
    button(R.id.widget_transport, if (active) WidgetAction.PAUSE else WidgetAction.PLAY, hasSong)
    button(R.id.widget_previous, WidgetAction.PREVIOUS, state.playing)
    button(R.id.widget_next, WidgetAction.NEXT, state.canNext)
    if (album) {
        views.setImageViewResource(R.id.widget_heart, if (state.favorite) R.drawable.widget_favorite else R.drawable.widget_heart)
        views.setContentDescription(R.id.widget_heart, context.getString(if (state.favorite) R.string.widget_unheart else R.string.widget_heart))
        button(R.id.widget_heart, if (state.favorite) WidgetAction.UNHEART else WidgetAction.HEART, hasSong)
        views.setProgressBar(R.id.widget_progress, 100, state.progress, false)
    }
    return views
}
