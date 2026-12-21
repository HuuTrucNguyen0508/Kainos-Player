package com.universalmusic.player.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.universalmusic.player.ui.theme.Stillwater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

/** SkyArt.qml chooses a composition by aspect ratio, independent of the installed wallpaper path. */
internal fun stillwaterArt(width: Int, height: Int) =
    if (width > height * 2.05) "/stillwater/3440.jpg" else "/stillwater/2560.jpg"

@Composable
internal actual fun StillwaterGround(modifier: Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier.background(Stillwater.ink)) {
        val path = stillwaterArt(constraints.maxWidth, constraints.maxHeight)
        val sky by produceState<ImageBitmap?>(null, path) {
            value = withContext(Dispatchers.IO) {
                Stillwater::class.java.getResourceAsStream(path)?.use { stream ->
                    Image.makeFromEncoded(stream.readBytes()).use { it.toComposeImageBitmap() }
                }
            }
        }
        sky?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        content()
    }
}
