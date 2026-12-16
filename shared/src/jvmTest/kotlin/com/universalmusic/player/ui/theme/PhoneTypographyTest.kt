package com.universalmusic.player.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals

class PhoneTypographyTest {
    private fun Typography.readingStyles() = listOf(
        headlineLarge, headlineMedium, headlineSmall, titleLarge, titleMedium, titleSmall,
        bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
    )

    @Test fun onlyAndroidBelow1200UsesFolioReadingSizes() {
        val compact = listOf(32, 28, 24, 22, 18, 16, 16, 14, 12, 14, 12, 11)
        val wide = listOf(42, 37, 32, 29, 21, 18, 21, 18, 16, 18, 16, 14)
        for (platform in listOf("Android", "Linux")) for (width in listOf(839, 840, 1199, 1200)) {
            for (scale in listOf(1f, 1.3f, 2f)) with(Density(2f, scale)) {
                val phone = usesPhoneTypography((width * 2).toDp(), platform)
                for (skin in Skin.entries) {
                    val type = skinTokens(skin, phone = phone).typography
                    val original = skinTokens(skin).typography
                    val case = "$platform $width dp $scale $skin"
                    if (skin == Skin.NYX || skin == Skin.FOLIO) assertEquals(original, type, case)
                    if (skin == Skin.NYX) continue
                    val sizes = if (skin == Skin.FOLIO || platform == "Android" && width < 1200) compact else wide
                    assertEquals(original.displaySmall, type.displaySmall, case)
                    val previous = original.readingStyles()
                    type.readingStyles().forEachIndexed { index, style ->
                        val size = sizes[index]
                        val leading = if (skin == Skin.FROST && index == 0) 1.15f else 1.3f
                        assertEquals(previous[index].copy(fontSize = size.sp, lineHeight = (size * leading).sp), style, case)
                        assertEquals(size * scale * 2, style.fontSize.toPx(), 0.001f, case)
                    }
                    if (skin == Skin.FROST) assertEquals(FontWeight.ExtraLight, type.headlineLarge.fontWeight)
                }
            }
        }
    }
}
