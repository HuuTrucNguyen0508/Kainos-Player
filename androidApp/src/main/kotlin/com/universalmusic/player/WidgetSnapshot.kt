package com.universalmusic.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.universalmusic.player.domain.playback.NowPlayingState
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class WidgetSnapshot(
    val entry: String = "",
    val title: String = "",
    val artist: String = "",
    val favorite: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val failed: Boolean = false,
    val canNext: Boolean = false,
    val progress: Int = 0,
    val cover: Bitmap? = null,
)

private const val PROGRESS_INTERVAL_MS = 5_000L

internal fun NowPlayingState.widgetSnapshot(): WidgetSnapshot {
    val entry = widgetEntry ?: return WidgetSnapshot()
    val song = track ?: return WidgetSnapshot()
    val duration = durationMs ?: song.durationMs ?: 0L
    val position = positionMs / PROGRESS_INTERVAL_MS * PROGRESS_INTERVAL_MS
    return WidgetSnapshot(
        entry, song.title.take(512), song.artistLine.take(512), favorite, isPlaying,
        buffering, error != null,
        progress = if (duration > 0) (position.coerceIn(0, duration) * 100.0 / duration).toInt() else 0,
    )
}

// One atomic record prevents a new title acquiring the previous cover after process death.
// Never persist the artwork URL, resolved sources, or a playing state.
internal class WidgetCache(context: Context) {
    private val file = File(context.filesDir, "player-widget-v1")

    fun read(): WidgetSnapshot = try {
        DataInputStream(file.inputStream().buffered()).use { input ->
            WidgetSnapshot(
                entry = input.readUTF(), title = input.readUTF(), artist = input.readUTF(),
                favorite = input.readBoolean(), progress = input.readInt(),
                cover = if (input.readBoolean()) BitmapFactory.decodeStream(input) else null,
            )
        }
    } catch (_: java.io.IOException) {
        WidgetSnapshot()
    }

    fun write(snapshot: WidgetSnapshot) {
        val temp = File(file.parentFile, "${file.name}.new")
        DataOutputStream(temp.outputStream().buffered()).use { out ->
            out.writeUTF(snapshot.entry)
            out.writeUTF(snapshot.title)
            out.writeUTF(snapshot.artist)
            out.writeBoolean(snapshot.favorite)
            out.writeInt(snapshot.progress)
            out.writeBoolean(snapshot.cover != null)
            snapshot.cover?.let { check(it.compress(Bitmap.CompressFormat.PNG, 100, out)) }
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}

private const val COVER_PX = 288

internal suspend fun widgetCover(context: Context, url: String): Bitmap? {
    val request = ImageRequest.Builder(context).data(url).size(COVER_PX)
        .scale(Scale.FIT).allowHardware(false).build()
    val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: return null
    val bitmap = image.toBitmap()
    val size = minOf(bitmap.width, bitmap.height, COVER_PX)
    val cover = createBitmap(size, size)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(android.graphics.Matrix().apply {
            val scale = size.toFloat() / minOf(bitmap.width, bitmap.height)
            setScale(scale, scale)
            postTranslate((size - bitmap.width * scale) / 2, (size - bitmap.height * scale) / 2)
        })
    }
    Canvas(cover).drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size / 6f, size / 6f, paint)
    return cover
}
