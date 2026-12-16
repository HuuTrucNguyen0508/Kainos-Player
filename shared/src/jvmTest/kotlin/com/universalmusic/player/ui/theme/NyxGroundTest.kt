package com.universalmusic.player.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.components.NyxGround
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class NyxGroundTest {
    @Test fun portraitAndDesktopShowGridBeforeAndAfterSkyLoads() = runBlocking {
        renderSky("phone", 1236, 2745, Density(3f), NyxSpacing(9f, 3.dp))
        renderSky("desktop", 1280, 800, Density(1f), nyxSpacing(Density(1f)))
    }

    private suspend fun renderSky(name: String, width: Int, height: Int, density: Density, spacing: NyxSpacing) {
        val cell = spacing.cellPx.toInt()
        val middle = height / 2 / cell * cell + 1
        val scene = ImageComposeScene(width, height, density = density) {
            KainosTheme(nyxPalette(), skinTokens(Skin.NYX)) {
                CompositionLocalProvider(LocalNyxSpacing provides spacing) {
                    NyxGround(Modifier.fillMaxSize()) {}
                }
            }
        }
        try {
            scene.render(0).use { frame ->
                Bitmap.makeFromImage(frame).use { pixels ->
                    val line = pixels.getColor(0, 1)
                    assertNotEquals(line, pixels.getColor(1, 1))
                    assertEquals(line, pixels.getColor(cell, 1))
                    assertEquals(line, pixels.getColor(1, cell - 1))
                    assertNotEquals(pixels.getColor(1, 1), pixels.getColor(1, middle))
                }
            }
            withTimeout(5_000) {
                while (true) {
                    delay(16)
                    scene.render(System.nanoTime()).use { frame ->
                        val skyVisible = Bitmap.makeFromImage(frame).use { pixels ->
                            assertEquals(pixels.getColor(0, 1), pixels.getColor(cell, 1))
                            (1 until width step cell).any { x -> pixels.getColor(x, middle) != pixels.getColor(1, middle) }
                        }
                        if (!skyVisible) return@use
                        val output = Path.of("build", "skin-tests", "nyx-$name.png")
                        Files.createDirectories(output.parent)
                        frame.encodeToData().use { Files.write(output, checkNotNull(it).bytes) }
                        return@withTimeout
                    }
                }
            }
        } finally {
            scene.close()
        }
    }
}
