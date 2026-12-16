package com.universalmusic.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.ui.screens.NowPlayingArtwork
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NowPlayingArtworkTest {
    @Test
    fun coverDoesNotUpscaleAListThumbnailFromSharedCache() = runBlocking {
        val file = Files.createTempFile("kainos-cover", ".png").toFile()
        ImageIO.write(BufferedImage(640, 640, BufferedImage.TYPE_INT_RGB), "png", file)
        val context = PlatformContext.INSTANCE
        val results = CopyOnWriteArrayList<SuccessResult>()
        val loader = ImageLoader.Builder(context).eventListener(object : EventListener() {
            override fun onSuccess(request: ImageRequest, result: SuccessResult) { results.add(result) }
        }).build()
        val previous = SingletonImageLoader.get(context)
        SingletonImageLoader.setUnsafe(loader)
        val scene = ImageComposeScene(500, 500)
        try {
            val url = file.toURI().toString()
            val thumbnail = loader.execute(ImageRequest.Builder(context).data(url).size(48)
                .precision(Precision.INEXACT).build()) as SuccessResult
            assertTrue(thumbnail.image.width < 500)
            // An unsampled cache entry is accepted at any display size by INEXACT requests.
            loader.memoryCache!![thumbnail.memoryCacheKey!!] = MemoryCache.Value(thumbnail.image)
            results.clear()
            scene.setContent {
                Column(Modifier.fillMaxSize()) {
                    NowPlayingArtwork("Cover", Artwork(url), 500.dp, false, false, Color.Red) {}
                }
            }
            val deadline = System.nanoTime() + 5_000_000_000L
            while (results.isEmpty() && System.nanoTime() < deadline) {
                scene.render(0).close()
                kotlinx.coroutines.delay(10)
            }
            assertTrue(results.isNotEmpty(), "Cover request completed")
            val result = results.last()
            assertTrue(result.image.width >= 500,
                "Cover decoded ${result.image.width}px for 500px bounds; source=${result.dataSource}, sampled=${result.isSampled}, precision=${result.request.precision}")
        } finally {
            scene.close()
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            file.delete()
        }
    }

    @Test fun previousCoverExpiresAndMissingOrFailedArtShowsTheSeededTile() = runBlocking {
        fun cover(rgb: Int) = Files.createTempFile("kainos-cover", ".png").toFile().also {
            val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
            image.setRGB(0, 0, rgb)
            ImageIO.write(image, "png", it)
        }
        val red = cover(0xff0000)
        val blue = cover(0x0000ff)
        val current = mutableStateOf<File?>(null)
        val loading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                if (chain.request.data == blue.toURI().toString()) {
                    loading.complete(Unit)
                    release.await()
                }
                chain.proceed()
            })
        }.build()
        SingletonImageLoader.setUnsafe(loader)
        val scene = ImageComposeScene(120, 120)
        var frameTime = 0L
        fun center() = scene.render(frameTime.also { frameTime += 16_000_000L }).use { image ->
            Bitmap.makeFromImage(image).use { it.getColor(60, 60) and 0xffffff }
        }
        suspend fun renderUntil(condition: () -> Boolean) = withTimeout(5_000) {
            do {
                center()
                delay(10)
            } while (!condition())
        }
        try {
            scene.setContent {
                val file = current.value
                Column {
                    NowPlayingArtwork("Glass Harbour", file?.let { Artwork(it.toURI().toString()) }, 120.dp, false, false, Color.Black) {}
                }
            }
            val placeholder = center()
            current.value = red
            renderUntil { center() == 0xff0000 }
            current.value = blue
            renderUntil { loading.isCompleted }
            assertEquals(0xff0000, center())
            val effects = skinTokens(Skin.FOLIO).motion.effects
            withTimeout(550L + effects.durationMs + 300) {
                delay(550)
                renderUntil { center() == placeholder }
            }
            assertEquals(placeholder, center(), "slow replacement")
            release.complete(Unit)
            renderUntil { center() == 0x0000ff }
            current.value = null
            assertEquals(placeholder, center(), "missing cover")
            current.value = red
            renderUntil { center() == 0xff0000 }
            current.value = File(red.path + ".missing")
            renderUntil { center() == placeholder }
        } finally {
            scene.close()
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            red.delete()
            blue.delete()
        }
    }
}
