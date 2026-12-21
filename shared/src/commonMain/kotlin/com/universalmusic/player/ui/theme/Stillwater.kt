package com.universalmusic.player.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Shell Tokens.qml supplies the ink, type and lights. Opaque controls use the companion T3 surfaces. */
internal object Stillwater {
    val ink = Color(0xFF091B22)
    val surface = Color(0xFF102931)
    val raised = Color(0xFF193940)
    val text = Color(0xFFF5EDD9)
    val muted = Color(0xFFB0C7C4)
    val glass = Color(0xFF93D6C9)
    val tide = Color(0xFF55AAAB)
    val track = Color(0x2393D6C9)
    val skyRing = Color(0x4D93D6C9)
    val peach = Color(0xFFFFB47D)
    val rose = Color(0xFFFFAAA2)
    val accentSurface = Color(0xFF44332C)
    val errorSurface = Color(0xFF472932)
    val line = Color(0xFF315057)
    val slab = Color(0xEC091B22)
    val card = Color(0xF5102931)
    val marker = 3.dp
    val coverDetailMin = 96.dp
    val veil = Color(0xB8071921)
    val pill = Color(0x1093D6C9)
    val pillRing = Color(0x3093D6C9)
    val chipRing = Color(0x4A93D6C9)

    val palette by lazy {
        val scheme = darkColorScheme().copy(
            primary = peach, onPrimary = ink, primaryContainer = accentSurface, onPrimaryContainer = peach,
            secondary = glass, onSecondary = ink, secondaryContainer = raised, onSecondaryContainer = glass,
            tertiary = muted, onTertiary = ink, tertiaryContainer = raised, onTertiaryContainer = text,
            error = rose, onError = ink, errorContainer = errorSurface, onErrorContainer = text,
            background = ink, onBackground = text, surface = ink, onSurface = text,
            surfaceDim = ink, surfaceBright = raised, surfaceTint = Color.Transparent,
            surfaceContainerLowest = ink, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
            surfaceVariant = raised, onSurfaceVariant = muted, outline = muted, outlineVariant = line,
            inverseSurface = text, inverseOnSurface = ink, inversePrimary = accentSurface, scrim = ink,
            primaryFixed = text, primaryFixedDim = peach, onPrimaryFixed = ink, onPrimaryFixedVariant = accentSurface,
            secondaryFixed = text, secondaryFixedDim = glass, onSecondaryFixed = ink, onSecondaryFixedVariant = raised,
            tertiaryFixed = text, tertiaryFixedDim = muted, onTertiaryFixed = ink, onTertiaryFixedVariant = surface,
        )
        KainosPalette(
            scheme = scheme,
            accents = AccentRamp(
                red = rose, orange = peach, yellow = peach, green = glass, teal = glass,
                blue = glass, purple = glass, pink = rose, gray = muted,
            ),
            ground = ink, sheet = surface, tile = raised, hair = Color(0x2FACDED0),
            rule = Color(0x4593D6C9), isDark = true,
        )
    }
}

internal val Skin.stillwater: Stillwater? get() = if (this == Skin.STILLWATER) Stillwater else null
