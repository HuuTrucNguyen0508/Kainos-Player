package com.universalmusic.player.ui.components

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object NyxSkyResources {
    val bitmap: ImageBitmap? by lazy {
        javaClass.getResourceAsStream("/nyx/nyx-art-288x512.png")?.use {
            val bytes = it.readBytes()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    }
}

@Composable
internal actual fun rememberNyxSkyBitmap(windowSize: IntSize, cellPx: Int): ImageBitmap? =
    produceState<ImageBitmap?>(null) {
        value = withContext(Dispatchers.IO) { NyxSkyResources.bitmap }
    }.value
