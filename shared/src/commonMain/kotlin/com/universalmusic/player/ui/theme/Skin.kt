package com.universalmusic.player.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.universalmusic.player.data.settings.SkinChoice
import com.universalmusic.player.platform.platformLabel

enum class Skin { FOLIO, CAELESTIA, FROST, NYX, STILLWATER, TIDELIGHT }
enum class SeekStyle { RULED, WAVY, LINE, CELLS, METER }
enum class GroundStyle { DOTTED_PAPER, PLAIN, WALLPAPER, SKY }

data class Rounding(
    val extraSmall: Dp, val small: Dp, val normal: Dp, val large: Dp,
    val largeIncreased: Dp, val extraLarge: Dp, val extraLargeIncreased: Dp,
    val extraExtraLarge: Dp,
    val full: RoundedCornerShape = RoundedCornerShape(50),
)

data class MotionSpec(val durationMs: Int, val easing: Easing)

data class Motion(
    val standard: MotionSpec,
    val spatial: MotionSpec,
    val fastSpatial: MotionSpec,
    val effects: MotionSpec,
    val slowEffects: MotionSpec,
)

data class SkinTokens(
    val skin: Skin,
    val typography: Typography,
    val display: FontFamily,
    val shapes: Shapes,
    val rounding: Rounding,
    val motion: Motion,
    val seek: SeekStyle,
    val ground: GroundStyle,
)

fun resolveSkin(
    choice: SkinChoice,
    platform: String = platformLabel(),
    desktopEnv: Skin? = null,
): Skin = when (choice) {
    SkinChoice.FOLIO -> Skin.FOLIO
    SkinChoice.CAELESTIA -> Skin.CAELESTIA
    SkinChoice.FROST -> Skin.FROST
    SkinChoice.STILLWATER -> if (platform == "Linux") Skin.STILLWATER else Skin.FOLIO
    SkinChoice.NYX -> Skin.NYX
    SkinChoice.TIDELIGHT, SkinChoice.PLATFORM_DEFAULT -> if (platform == "Android") Skin.TIDELIGHT else desktopEnv ?: Skin.CAELESTIA
}

internal expect fun stillwaterFontFamily(): FontFamily
internal expect fun caelestiaFontFamily(): FontFamily
internal expect fun folioDisplayFontFamily(): FontFamily
internal expect fun folioBodyFontFamily(): FontFamily
/** Frost's Fira Sans, and its ExtraLight cut for large figures (the shell's clock and track title). */
internal expect fun frostFontFamily(): FontFamily
internal expect fun frostThinFontFamily(): FontFamily
/** Nyx's Rubik (variable font 300–900: 400/500 UI, 800 grid-cut display). */
internal expect fun nyxFontFamily(): FontFamily
/** Physical pixels per grid cell for Nyx (5 px on desktop, 3 dp snapped to whole px on Android). */
internal expect fun nyxCellPx(density: Density): Float

/** Desktop Nyx is drawn 1.2x the design (6 px cells, type to match); Android keeps the design size. */
internal expect val nyxTypeScale: Float

private fun typography(skin: Skin, display: FontFamily, body: FontFamily, phone: Boolean): Typography {
    val folio = skin == Skin.FOLIO
    val frost = skin == Skin.FROST
    val heading = when (skin) {
        Skin.FOLIO -> FontWeight.Normal
        Skin.TIDELIGHT -> FontWeight.Bold
        else -> FontWeight.Medium
    }
    val titleFamily = if (frost) body else display
    val figure = if (frost) FontWeight.ExtraLight else heading
    fun size(mobile: Int, folioDesktop: Int, wide: Int) = when {
        phone -> mobile
        folio -> folioDesktop
        else -> wide
    }
    fun style(size: Int, family: FontFamily = body, weight: FontWeight = FontWeight.Normal, line: Float = 1.3f) =
        TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = (size * line).sp, fontWeight = weight)

    return Typography(
        displayLarge = style(57, display, figure, if (frost) 1.1f else 1.3f),
        displayMedium = style(45, display, figure, if (frost) 1.1f else 1.3f),
        displaySmall = style(if (folio) 36 else 42, display, figure, if (frost) 1.15f else 1.3f),
        headlineLarge = style(size(32, 32, 42), display, figure, if (frost) 1.15f else 1.3f),
        headlineMedium = style(size(28, 28, 37), titleFamily, heading),
        headlineSmall = style(size(24, 24, 32), titleFamily, heading),
        titleLarge = style(size(20, 22, 29), titleFamily, heading),
        titleMedium = style(size(17, 18, 21), titleFamily, heading),
        titleSmall = style(size(15, 16, 18), titleFamily, heading),
        bodyLarge = style(size(17, 16, 21)), bodyMedium = style(size(15, 14, 18)), bodySmall = style(size(13, 12, 16)),
        labelLarge = style(size(15, 14, 18), weight = FontWeight.Medium),
        labelMedium = style(size(13, 12, 16), weight = FontWeight.Medium),
        labelSmall = style(size(12, 11, 14)),
    )
}

fun skinTokens(skin: Skin, cell: Dp = 5.dp, phone: Boolean = false): SkinTokens {
    if (skin == Skin.TIDELIGHT) {
        val family = stillwaterFontFamily() // bundled Kainos Sans on Android
        val rounding = Rounding(6.dp, 10.dp, 14.dp, 18.dp, 22.dp, 24.dp, 28.dp, 34.dp)
        return SkinTokens(skin, typography(skin, family, family, phone), family, Shapes(
            RoundedCornerShape(6.dp), RoundedCornerShape(10.dp), RoundedCornerShape(14.dp),
            RoundedCornerShape(22.dp), RoundedCornerShape(28.dp),
        ), rounding, shellMotion(), SeekStyle.LINE, GroundStyle.PLAIN)
    }
    if (skin == Skin.STILLWATER) return stillwaterTokens()
    if (skin == Skin.FROST) return frostTokens(phone)
    if (skin == Skin.NYX) return nyxTokens(cell)
    val folio = skin == Skin.FOLIO
    val display = if (folio) folioDisplayFontFamily() else caelestiaFontFamily()
    val body = if (folio) folioBodyFontFamily() else display
    val typography = typography(skin, display, body, phone)
    val rounding = if (folio) Rounding(2.dp, 4.dp, 8.dp, 12.dp, 16.dp, 20.dp, 24.dp, 32.dp)
        else Rounding(4.dp, 8.dp, 12.dp, 16.dp, 20.dp, 28.dp, 32.dp, 48.dp)
    val standard = CubicBezierEasing(.2f, 0f, 0f, 1f)
    val motion = if (folio) Motion(
        MotionSpec(180, standard), MotionSpec(220, standard), MotionSpec(140, standard),
        MotionSpec(120, standard), MotionSpec(180, standard),
    ) else Motion(
        MotionSpec(300, standard), MotionSpec(500, CubicBezierEasing(.38f, 1.21f, .22f, 1f)),
        MotionSpec(350, CubicBezierEasing(.42f, 1.67f, .21f, .9f)),
        MotionSpec(200, CubicBezierEasing(.34f, .8f, .34f, 1f)),
        MotionSpec(300, CubicBezierEasing(.34f, .88f, .34f, 1f)),
    )
    return SkinTokens(skin, typography, display, Shapes(
        extraSmall = RoundedCornerShape(rounding.extraSmall), small = RoundedCornerShape(rounding.small),
        medium = RoundedCornerShape(rounding.normal), large = RoundedCornerShape(rounding.large),
        extraLarge = RoundedCornerShape(rounding.extraLarge),
    ), rounding, motion, if (folio) SeekStyle.RULED else SeekStyle.WAVY,
        if (folio) GroundStyle.DOTTED_PAPER else GroundStyle.PLAIN)
}

private fun stillwaterTokens(): SkinTokens {
    val family = stillwaterFontFamily()
    val tracking = (-0.045).em
    fun style(size: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = family, fontSize = size.sp, fontWeight = weight,
        lineHeight = (size * if (size >= 32) 1.12f else 1.3f).sp,
        fontFeatureSettings = "tnum",
        letterSpacing = if (size >= 32) tracking else 0.em,
    )
    val typography = Typography(
        displayLarge = style(52), displayMedium = style(52),
        displaySmall = style(32), headlineLarge = style(32),
        headlineMedium = style(32, FontWeight.Medium), headlineSmall = style(24, FontWeight.Medium),
        titleLarge = style(24, FontWeight.Medium), titleMedium = style(18, FontWeight.Medium),
        titleSmall = style(16, FontWeight.Medium), bodyLarge = style(18), bodyMedium = style(16),
        bodySmall = style(14), labelLarge = style(16, FontWeight.Medium),
        labelMedium = style(14, FontWeight.Medium), labelSmall = style(13, FontWeight.Medium),
    )
    val rounding = Rounding(2.dp, 7.dp, 9.dp, 12.dp, 12.dp, 16.dp, 16.dp, 16.dp, RoundedCornerShape(7.dp))
    return SkinTokens(Skin.STILLWATER, typography, family, Shapes(
        extraSmall = RoundedCornerShape(rounding.extraSmall), small = RoundedCornerShape(rounding.small),
        medium = RoundedCornerShape(rounding.normal), large = RoundedCornerShape(rounding.large),
        extraLarge = RoundedCornerShape(rounding.extraLarge),
    ), rounding, shellMotion(), SeekStyle.METER, GroundStyle.WALLPAPER)
}

private fun shellMotion(): Motion {
    val standard = CubicBezierEasing(.2f, 0f, 0f, 1f)
    return Motion(
        MotionSpec(200, standard), MotionSpec(260, standard), MotionSpec(160, standard),
        MotionSpec(140, standard), MotionSpec(220, standard),
    )
}

/**
 * Frost follows the shell's Frost tokens: Fira Sans at Caelestia's sizes, ExtraLight figures, slab
 * radius 22 down to detail 6, quick standard motion, a thin seek line and the wallpaper as ground.
 */
private fun frostTokens(phone: Boolean): SkinTokens {
    val thin = frostThinFontFamily()
    val typography = typography(Skin.FROST, thin, frostFontFamily(), phone)
    // The shell's one scale: 22 slabs, 18 cards, 14 rows and fields, 12 and under for small details.
    val rounding = Rounding(6.dp, 10.dp, 14.dp, 18.dp, 18.dp, 22.dp, 22.dp, 22.dp)
    val motion = shellMotion()
    return SkinTokens(Skin.FROST, typography, thin, Shapes(
        extraSmall = RoundedCornerShape(rounding.extraSmall), small = RoundedCornerShape(rounding.small),
        medium = RoundedCornerShape(rounding.normal), large = RoundedCornerShape(rounding.large),
        extraLarge = RoundedCornerShape(rounding.extraLarge),
    ), rounding, motion, SeekStyle.LINE, GroundStyle.WALLPAPER)
}

/**
 * Nyx follows the shell's Nyx style (`styles/nyx`) and T3 Code's Nyx Plus theme: Rubik across all
 * roles (800 ExtraBold for grid-cut display titles, 500 Medium for headlines/titles/labels, 400 for
 * body), whole-cell radii with no capsules, quick standard motion, cell meters and the nebula sky.
 */
private fun nyxTokens(cell: Dp = 5.dp): SkinTokens {
    val rubik = nyxFontFamily()
    fun displayStyle(size: Float) = TextStyle(
        fontFamily = rubik,
        fontSize = (size * nyxTypeScale).sp,
        lineHeight = (size * nyxTypeScale).sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.015).em,
        fontFeatureSettings = "tnum",
    )
    fun uiStyle(size: Float, weight: FontWeight = FontWeight.Normal, tabular: Boolean = false) = TextStyle(
        fontFamily = rubik,
        fontSize = (size * nyxTypeScale).sp,
        lineHeight = (size * nyxTypeScale * 1.3f).sp,
        fontWeight = weight,
        fontFeatureSettings = if (tabular) "tnum" else null,
    )
    val typography = Typography(
        displayLarge = displayStyle(80f),
        displayMedium = displayStyle(52f),
        displaySmall = displayStyle(40f),
        headlineLarge = uiStyle(30f, FontWeight.Medium),
        headlineMedium = uiStyle(26f, FontWeight.Medium),
        headlineSmall = uiStyle(22f, FontWeight.Medium),
        titleLarge = uiStyle(20f, FontWeight.Medium),
        titleMedium = uiStyle(16f, FontWeight.Medium),
        titleSmall = uiStyle(14f, FontWeight.Medium),
        bodyLarge = uiStyle(15f),
        bodyMedium = uiStyle(13.5f),
        bodySmall = uiStyle(12.5f),
        labelLarge = uiStyle(13.5f, FontWeight.Medium, tabular = true),
        labelMedium = uiStyle(12.5f, FontWeight.Medium, tabular = true),
        labelSmall = uiStyle(11.5f, FontWeight.Normal, tabular = true),
    )
    // Whole-cell radii (1, 1, 2, 3, 3, 4, 4, 4 cells). Nyx has no capsules: full is 1 cell.
    val rounding = Rounding(
        extraSmall = cell,
        small = cell,
        normal = cell * 2,
        large = cell * 3,
        largeIncreased = cell * 3,
        extraLarge = cell * 4,
        extraLargeIncreased = cell * 4,
        extraExtraLarge = cell * 4,
        full = RoundedCornerShape(cell),
    )
    val motion = shellMotion()
    return SkinTokens(
        skin = Skin.NYX,
        typography = typography,
        display = rubik,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(rounding.extraSmall),
            small = RoundedCornerShape(rounding.small),
            medium = RoundedCornerShape(rounding.normal),
            large = RoundedCornerShape(rounding.large),
            extraLarge = RoundedCornerShape(rounding.extraLarge),
        ),
        rounding = rounding,
        motion = motion,
        seek = SeekStyle.CELLS,
        ground = GroundStyle.SKY,
    )
}
