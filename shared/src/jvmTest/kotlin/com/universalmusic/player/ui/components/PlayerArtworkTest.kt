package com.universalmusic.player.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.ui.screens.NowPlayingArtworkFrame
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.skinTokens
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@OptIn(coil3.annotation.DelicateCoilApi::class, ExperimentalTestApi::class)
class PlayerArtworkTest {
    private fun cover(rgb: Int) = Files.createTempFile("player-art", ".png").toFile().also {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, rgb)
        ImageIO.write(image, "png", it)
    }

    @Test fun warmSkipsRequestEachCoverOnce() = runBlocking {
        val files = listOf(cover(0xff0000), cover(0x0000ff))
        val current = mutableStateOf(files.first())
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val results = CopyOnWriteArrayList<SuccessResult>()
        val loader = ImageLoader.Builder(context).eventListener(object : EventListener() {
            override fun onSuccess(request: ImageRequest, result: SuccessResult) { results.add(result) }
        }).build()
        SingletonImageLoader.setUnsafe(loader)
        val scene = ImageComposeScene(480, 320)
        try {
            scene.setContent {
                val art = Artwork(current.value.toURI().toString())
                Column {
                    NowPlayingArtworkFrame("Track", art, Color.Black, Modifier.size(160.dp))
                    MiniPlayerBar("Track", "Artist", art, false, null, {}, {}, {})
                }
            }
            var time = 0L
            fun render() = scene.render(time.also { time += 16_000_000 }).close()
            for ((index, file) in (files + files).withIndex()) {
                current.value = file
                val count = if (index < 2) 3 else 2 // Only cold loads sample Album Light.
                withTimeout(5000) {
                    while (results.size < count) {
                        render()
                        delay(10)
                    }
                }
                repeat(24) { render() }
                assertEquals(count, results.size)
                results.clear()
            }
        } finally {
            scene.close()
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            files.forEach { it.delete() }
        }
    }

    @Test fun cachedCoverIsVisibleOnFirstFrameAfterReopen() = redCoverScene { visible, _, frame ->
        withTimeout(5000) { while (frame(true) != 0xff0000) delay(10) }
        visible.value = false
        frame(true)
        visible.value = true
        repeat(16) { assertEquals(0xff0000, frame(true), "Reopened frame $it") }
    }

    @Test fun fadingTileKeepsItsSeed() = redCoverScene { _, label, frame ->
        val tile = frame(true)
        withTimeout(5000) { while (frame(true) == tile) delay(10) }
        val blend = frame(false)
        assertTrue(blend != 0xff0000)
        label.value = "Track B"
        assertEquals(blend, frame(false), "Label changed the outgoing tile")
    }

    private fun redCoverScene(
        check: suspend (MutableState<Boolean>, MutableState<String>, (Boolean) -> Int) -> Unit,
    ) = runBlocking {
        val red = cover(0xff0000)
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val release = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                release.await()
                chain.proceed()
            })
        }.build()
        SingletonImageLoader.setUnsafe(loader)
        val scene = ImageComposeScene(160, 160)
        val visible = mutableStateOf(true)
        var time = 0L
        val label = mutableStateOf("Track")
        fun frame(advance: Boolean): Int {
            if (advance) time += 16_000_000
            return scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { it.getColor(40, 40) and 0xffffff }
            }
        }
        try {
            val art = Artwork(red.toURI().toString())
            scene.setContent {
                if (visible.value) ArtworkImage(art, label.value, Modifier.size(160.dp),
                    precision = Precision.EXACT, retainWhileLoading = true)
            }
            frame(true)
            release.complete(Unit)
            check(visible, label, ::frame)
        } finally {
            scene.close()
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            red.delete()
        }
    }

    @Test fun interruptedFadeKeepsBothColors() = transitions(Precision.EXACT, 160, interrupt = true)

    @Test fun fullCover() = transitions(Precision.EXACT, 160)
    @Test fun miniCover() = transitions(null, 44)
    @Test fun zeroDuration() = transitions(Precision.EXACT, 160, snap = true)

    private fun transitions(precision: Precision?, size: Int, snap: Boolean = false, interrupt: Boolean = false) {
        val red = cover(0xff0000)
        val blue = cover(0x0000ff)
        val green = cover(0x00ff00)
        val files = listOf(red, blue, green)
        val current = mutableStateOf<Artwork?>(null)
        val label = mutableStateOf("Track")
        val pending = CompletableDeferred<Unit>()
        val stale = CompletableDeferred<Unit>()
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val requests = CopyOnWriteArrayList<Any>()
        val failed = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                requests.add(chain.request.data)
                when (chain.request.data) {
                    blue.toURI().toString() -> pending.await()
                    green.toURI().toString() -> stale.await()
                }
                chain.proceed()
            })
        }.eventListener(object : EventListener() {
            override fun onError(request: ImageRequest, result: ErrorResult) { failed.complete(Unit) }
        }).build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            runDesktopComposeUiTest(width = size, height = size) {
                val base = skinTokens(Skin.FOLIO)
                val tokens = if (!snap) base else base.copy(
                    motion = base.motion.copy(effects = base.motion.effects.copy(durationMs = 0)),
                )
                mainClock.autoAdvance = false
                setContent {
                    CompositionLocalProvider(LocalSkinTokens provides tokens) {
                        ArtworkImage(current.value, label.value, Modifier.size(size.dp),
                            precision = precision, retainWhileLoading = true)
                    }
                }
                fun node() = onNodeWithContentDescription(label.value)
                val bounds = node().getBoundsInRoot()
                fun pixel(): Int {
                    assertEquals(bounds, node().getBoundsInRoot())
                    return node().captureToImage().toAwtImage().getRGB(size / 4, size / 4) and 0xffffff
                }
                fun frame() = mainClock.advanceTimeByFrame()
                fun settle(rgb: Int) = waitUntil(timeoutMillis = 5000) { frame(); pixel() == rgb }
                fun show(url: String?) {
                    current.value = url?.let { Artwork(it) }
                    frame()
                }
                val tile = pixel()
                show(red.toURI().toString())
                settle(0xff0000)
                show(blue.toURI().toString())
                mainClock.advanceTimeBy(399, ignoreFrameDuration = true)
                assertEquals(0xff0000, pixel())
                mainClock.advanceTimeBy(1, ignoreFrameDuration = true)
                frame()
                frame()
                if (!snap) {
                    frame()
                    assertTrue(pixel() !in listOf(tile, 0xff0000), "Expected a blend into the tile")
                }
                if (snap) assertEquals(tile, pixel())
                else settle(tile)
                pending.complete(Unit)
                waitUntil(timeoutMillis = 5000) { frame(); pixel() != tile }
                if (snap) assertEquals(0x0000ff, pixel())
                else assertTrue(pixel() != 0x0000ff, "Late art should fade in")
                settle(0x0000ff)
                show(green.toURI().toString())
                waitUntil(timeoutMillis = 5000) { requests.contains(green.toURI().toString()) }
                show(red.toURI().toString())
                if (!snap) {
                    waitUntil(timeoutMillis = 5000) { frame(); pixel() != 0x0000ff }
                    val blend = pixel()
                    assertTrue(blend and 0xff > 0 && blend shr 16 > 0, "Warm skip must blend red and blue")
                }
                if (interrupt) {
                    show(blue.toURI().toString())
                    repeat(3) {
                        frame()
                        val color = pixel()
                        assertTrue(color and 0xff > 0 && color shr 16 > 0, "Skip dropped a layer at frame $it")
                    }
                    settle(0x0000ff)
                    return@runDesktopComposeUiTest
                }
                settle(0xff0000)
                stale.complete(Unit)
                label.value = "Repeated"
                mainClock.advanceTimeBy(600)
                assertEquals(0xff0000, pixel())
                assertEquals(4, requests.size)
                show(null)
                val missing = pixel()
                assertTrue(missing != 0xff0000, "Missing art must clear the cover immediately")
                show(red.toURI().toString())
                settle(0xff0000)
                show(red.toURI().toString() + ".missing")
                waitUntil(timeoutMillis = 5000) { failed.isCompleted }
                frame()
                frame()
                assertEquals(missing, pixel(), "Failed art must clear before retention expires")
            }
        } finally {
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            files.forEach { it.delete() }
        }
    }
}
