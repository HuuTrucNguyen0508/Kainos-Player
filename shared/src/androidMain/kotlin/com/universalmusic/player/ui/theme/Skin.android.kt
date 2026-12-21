package com.universalmusic.player.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.universalmusic.player.shared.R
import kotlin.math.roundToInt

@OptIn(ExperimentalTextApi::class)
private val kainosSans = FontFamily(
    Font(R.font.kainos_sans, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.kainos_sans, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.kainos_sans, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.kainos_sans, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
)
private val notoSerif = FontFamily(Font(R.font.noto_serif))
private val firaSans = FontFamily(
    Font(R.font.fira_sans_extra_light, FontWeight.ExtraLight),
    Font(R.font.fira_sans_regular, FontWeight.Normal),
    Font(R.font.fira_sans_medium, FontWeight.Medium),
)

internal actual fun stillwaterFontFamily(): FontFamily = kainosSans
internal actual fun caelestiaFontFamily(): FontFamily = kainosSans
internal actual fun folioDisplayFontFamily(): FontFamily = notoSerif
internal actual fun folioBodyFontFamily(): FontFamily = kainosSans
internal actual fun frostFontFamily(): FontFamily = firaSans
internal actual fun frostThinFontFamily(): FontFamily = firaSans

@OptIn(ExperimentalTextApi::class)
private val androidNyxFamily = FontFamily(
    Font(R.font.rubik, FontWeight.Normal, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.rubik, FontWeight.Medium, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.rubik, FontWeight.SemiBold, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.rubik, FontWeight.Bold, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    Font(R.font.rubik, FontWeight.ExtraBold, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(800))),
)

internal actual fun nyxFontFamily(): FontFamily = androidNyxFamily
internal actual fun nyxCellPx(density: Density): Float = (3f * density.density).roundToInt().coerceAtLeast(3).toFloat()
internal actual val nyxTypeScale: Float = 1f
