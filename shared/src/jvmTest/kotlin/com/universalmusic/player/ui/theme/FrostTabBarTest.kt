package com.universalmusic.player.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.universalmusic.player.ui.components.FrostGround
import com.universalmusic.player.ui.components.KainosTabBar
import com.universalmusic.player.ui.navigation.AppDestination
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotEquals

class FrostTabBarTest {
    @Test fun tabBarShowsTheGlassGradientBetweenTabs() {
        for (dark in listOf(false, true)) {
            val output = Path.of("build", "skin-tests", if (dark) "frost-dark.png" else "frost-light.png")
            renderSkinPng(output, 400, 100, frostPalette(dark), skinTokens(Skin.FROST)) {
                FrostGround(Modifier.fillMaxSize()) {
                    KainosTabBar(AppDestination.Home, onSelect = {})
                }
            }
            val image = ImageIO.read(output.toFile())
            assertNotEquals(image.getRGB(200, 15), image.getRGB(200, 55))
        }
    }
}
