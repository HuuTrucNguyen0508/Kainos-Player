package com.universalmusic.player.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.universalmusic.player.ui.components.KainosTabBar
import com.universalmusic.player.ui.components.NyxGridGround
import com.universalmusic.player.ui.navigation.AppDestination
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class NyxGroundTest {
    @Test fun gridWithoutWallpaperHasDistinctCellsAndRepeatingLines() {
        val output = Path.of("build", "skin-tests", "nyx.png")
        renderSkinPng(output, 400, 244, nyxPalette(), skinTokens(Skin.NYX)) {
            NyxGridGround(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    KainosTabBar(AppDestination.Home, onSelect = {})
                }
            }
        }
        val image = ImageIO.read(output.toFile())
        val line = image.getRGB(0, 1)
        assertNotEquals(line, image.getRGB(1, 1))
        assertEquals(line, image.getRGB(6, 1))
        assertEquals(line, image.getRGB(1, 5))
    }
}
