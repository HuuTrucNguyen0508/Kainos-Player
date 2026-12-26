package com.universalmusic.player.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.universalmusic.player.data.settings.FolioTint

@Composable
internal fun isTidelight() = LocalSkinTokens.current.skin == Skin.TIDELIGHT

/** The lightest colour Tidelight draws. Nothing in it is pure white. */
internal val TideCream = Color(0xFFFFF9EF)

/** Plum night behind artwork text, the mini player and the drawn horizon. */
internal val TideNight = Color(0xFF151832)
internal val TidePeach = Color(0xFFFFC2AC)

/**
 * The tint owns the controls and the sky. Album light never determines text colours. The default
 * tint is the launcher's Hanami: Day (cream, terracotta) and Twilight (plum, peach). The others
 * keep their own paper and ink.
 */
internal fun tidelightPalette(tint: FolioTint, dark: Boolean): KainosPalette {
    val base = folioPalette(tint, dark)
    val hanami = tint == FolioTint.FOLIO
    val ground = if (!hanami) base.ground else if (dark) TideNight else Color(0xFFFAF5EB)
    val paper = if (!hanami) base.sheet.takeUnless { it == Color.White } ?: TideCream else if (dark) Color(0xFF24233D) else TideCream
    // Some tints have a soft ink meant for bare paper. Tidelight also writes on filled shapes.
    val ink = if (!hanami) contrastingColor(base.scheme.onBackground, ground, if (dark) TideCream else Color(0xFF1C1A20), 9.0) else if (dark) Color(0xFFFFF3E1) else Color(0xFF32282B)
    val muted = if (!hanami) base.scheme.onSurfaceVariant else if (dark) Color(0xFFE7CED0) else Color(0xFF70524E)
    val heart = if (dark) Color(0xFFFF90A7) else Color(0xFFBE2050)
    val hue = when (tint) {
        FolioTint.FOLIO -> if (dark) TidePeach else Color(0xFFA33935)
        FolioTint.CATPPUCCIN -> base.accents.blue
        else -> base.scheme.primary
    }
    val wash = if (hanami) {
        if (dark) Color(0xFF433A56) else Color(0xFFF6DDD0)
    } else lerp(ground, hue, if (dark) .085f else .17f)
    val soft = if (hanami) (if (dark) Color(0xFF302C49) else Color(0xFFF5E7D8)) else lerp(ground, ink, if (dark) .035f else .105f)
    // Labels sit on both the selected wash and the quiet fill, so they must read on either.
    fun readable(color: Color) = contrastingColor(contrastingColor(color, wash, ink, 4.6), soft, ink, 4.6)
    val primary = readable(hue)
    val on = if (dark) Color(0xFF2B1B2A) else TideCream
    val hair = lerp(ground, ink, if (dark) .08f else .22f)
    val rule = contrastingColor(muted, wash, ink, 3.0)
    val scheme = base.scheme.copy(
        primary = primary, onPrimary = on, primaryContainer = wash, onPrimaryContainer = primary,
        secondary = primary, onSecondary = on, secondaryContainer = wash, onSecondaryContainer = primary,
        background = ground, onBackground = ink, surface = paper, onSurface = ink, surfaceTint = primary,
        surfaceVariant = soft, onSurfaceVariant = readable(muted),
        surfaceContainerLowest = ground, surfaceContainerLow = ground, surfaceContainer = paper,
        surfaceContainerHigh = paper, surfaceContainerHighest = soft, outline = rule, outlineVariant = hair,
        inverseSurface = ink, inverseOnSurface = ground, inversePrimary = contrastingColor(hue, ink, ground, 4.6),
    )
    return KainosPalette(scheme, base.accents.copy(teal = primary, pink = heart), ground, paper, soft, hair, rule, dark)
}
