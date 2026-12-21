package com.universalmusic.player.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.data.settings.SkinChoice
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals

class PhoneTypographyTest {
    private fun Typography.readingStyles() = listOf(
        headlineLarge, headlineMedium, headlineSmall, titleLarge, titleMedium, titleSmall,
        bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
    )

    private val phone = listOf(32, 28, 24, 20, 17, 15, 17, 15, 13, 15, 13, 12)
    private val folio = listOf(32, 28, 24, 22, 18, 16, 16, 14, 12, 14, 12, 11)
    private val wide = listOf(42, 37, 32, 29, 21, 18, 21, 18, 16, 18, 16, 14)

    @Test
    fun androidReadingSizesFollowTheWindow() {
        for (skin in Skin.entries.filter { it != Skin.STILLWATER }) {
            checkTheme(skin, "Android", 839, phone)
            checkTheme(skin, "Android", 1199, phone)
            checkTheme(skin, "Android", 1200, if (skin == Skin.FOLIO) folio else wide)
        }
    }

    @Test
    fun narrowDesktopKeepsItsOwnScale() {
        checkTheme(Skin.FOLIO, "Linux", 839, folio)
        checkTheme(Skin.CAELESTIA, "Linux", 839, wide)
        checkTheme(Skin.FROST, "Linux", 839, wide)
    }

    private fun checkTheme(skin: Skin, platform: String, width: Int, sizes: List<Int>) {
        val settings = AppSettings(skin = SkinChoice.valueOf(skin.name))
        lateinit var type: Typography
        val scene = ImageComposeScene(width * 2, 200, density = Density(2f), coroutineContext = StandardTestDispatcher()) {
            KainosTheme(settings, platform) { type = MaterialTheme.typography }
        }
        try {
            scene.render().close()
        } finally {
            scene.close()
        }
        val case = "$platform $width dp $skin"
        val original = skinTokens(skin).typography
        if (skin == Skin.NYX) {
            assertEquals(original, type, case)
            return
        }
        assertEquals(original.displayLarge, type.displayLarge, case)
        assertEquals(original.displayMedium, type.displayMedium, case)
        assertEquals(original.displaySmall, type.displaySmall, case)
        val previous = original.readingStyles()
        type.readingStyles().forEachIndexed { index, style ->
            val size = sizes[index]
            val leading = if (skin == Skin.FROST && index == 0) 1.15f else 1.3f
            assertEquals(previous[index].copy(fontSize = size.sp, lineHeight = (size * leading).sp), style, case)
        }
        if (skin == Skin.FROST) assertEquals(FontWeight.ExtraLight, type.headlineLarge.fontWeight)
    }
}
