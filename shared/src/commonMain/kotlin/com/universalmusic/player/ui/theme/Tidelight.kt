package com.universalmusic.player.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.universalmusic.player.data.settings.FolioTint

@Composable
internal fun isTidelight() = LocalSkinTokens.current.skin == Skin.TIDELIGHT

/** The tint owns the controls and the sky. Album light never determines text colours. */
internal fun tidelightPalette(tint: FolioTint, dark: Boolean): KainosPalette {
    val base = folioPalette(tint, dark)
    val ground = if (dark) Color(0xFF111F23) else Color(0xFFFCFDFC)
    val paper = if (dark) Color(0xFF1F3034) else Color.White
    val ink = if (dark) Color(0xFFF4FFFE) else Color(0xFF122629)
    val muted = if (dark) Color(0xFFB6CCCC) else Color(0xFF465B5E)
    val heart = if (dark) Color(0xFFFF90A7) else Color(0xFFBE2050)
    val hue = when (tint) {
        FolioTint.FOLIO -> if (dark) Color(0xFF81E7D5) else Color(0xFF006566)
        FolioTint.CATPPUCCIN -> base.accents.blue
        else -> base.scheme.primary
    }
    val wash = if (tint == FolioTint.FOLIO) {
        if (dark) Color(0xFF244746) else Color(0xFFD7F0EB)
    } else lerp(ground, hue, if (dark) .085f else .17f)
    val primary = contrastingColor(hue, wash, ink, 4.6)
    val on = if (dark) Color(0xFF072927) else Color.White
    val hair = lerp(ground, ink, if (dark) .08f else .22f)
    val rule = contrastingColor(muted, wash, ink, 3.0)
    val soft = lerp(ground, ink, if (dark) .035f else .105f)
    val scheme = base.scheme.copy(
        primary = primary, onPrimary = on, primaryContainer = wash, onPrimaryContainer = primary,
        secondary = primary, onSecondary = on, secondaryContainer = wash, onSecondaryContainer = primary,
        background = ground, onBackground = ink, surface = paper, onSurface = ink, surfaceTint = primary,
        surfaceVariant = soft, onSurfaceVariant = contrastingColor(muted, wash, ink, 4.6),
        surfaceContainerLowest = ground, surfaceContainerLow = ground, surfaceContainer = paper,
        surfaceContainerHigh = paper, surfaceContainerHighest = soft, outline = rule, outlineVariant = hair,
        inverseSurface = ink, inverseOnSurface = ground, inversePrimary = contrastingColor(hue, ink, ground, 4.6),
    )
    return KainosPalette(scheme, base.accents.copy(teal = primary, pink = heart), ground, paper, soft, hair, rule, dark)
}
