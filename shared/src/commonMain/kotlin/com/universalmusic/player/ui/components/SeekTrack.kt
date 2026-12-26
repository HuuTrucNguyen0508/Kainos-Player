package com.universalmusic.player.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.graphicsLayer
import com.universalmusic.player.data.feature.Waveform
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalNyxSpacing
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.NyxLightTokens
import com.universalmusic.player.ui.theme.SeekStyle
import com.universalmusic.player.ui.theme.Stillwater
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** What the track measures: playback time draws ticks and waves, a level (volume) stays plain. */
enum class SeekKind { Progress, Compact, Level }

internal val CompactSeekHeight = 12.dp
private const val WavePeriodMs = 2_000f

private val SeekStyle.progressHeight: Dp
    get() = when (this) {
        SeekStyle.RULED -> 36.dp
        SeekStyle.CELLS -> 32.dp
        SeekStyle.WAVY, SeekStyle.LINE, SeekStyle.METER -> 40.dp
    }

/**
 * The skin's seek drawing. Folio rules the line like a ledger: 30 s ticks, minute ticks with serif
 * numerals, ink for the played part and an accent dot at the playhead. Caelestia draws the shell's
 * slider: a wavy primary fill that drifts while playing, a pill handle with 4 dp gaps, and a stop dot.
 * A null [durationMs] on a progress track draws only the quiet rail.
 */
@Composable
fun SeekTrack(
    fraction: Float,
    durationMs: Long?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    scrubbing: Boolean = false,
    kind: SeekKind = SeekKind.Progress,
    waveform: Waveform? = null,
) {
    val tokens = LocalSkinTokens.current
    val bars = if (kind == SeekKind.Progress && durationMs != null) waveform else null
    if (bars == null) {
        PlainSeekTrack(fraction, durationMs, isPlaying, modifier, enabled, scrubbing, kind)
        return
    }
    // Peaks of a loud master sit within a few dB of each other and would draw as a block, so the
    // bars are cubed against the song's own loudest one.
    val levels = remember(bars) {
        val samples = bars.bars
        val loudest = samples.max().coerceAtLeast(1).toFloat()
        FloatArray(Waveform.BARS) { (samples[it] / loudest).let { level -> level * level * level } }
    }
    val effects = tokens.motion.effects
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { ready = true }
    val fade = animateFloatAsState(if (ready) 1f else 0f, tween(effects.durationMs, easing = effects.easing))
    val height = tokens.seek.progressHeight
    val scheme = LocalKainosPalette.current.scheme
    val active = when (tokens.seek) {
        SeekStyle.CELLS -> NyxLightTokens.highlight
        SeekStyle.METER -> Stillwater.tide
        else -> scheme.primary
    }
    val quiet = scheme.onSurface.copy(alpha = .26f)
    Box(modifier.fillMaxWidth().height(height)) {
        // Remove the original layer entirely once faded, including Caelestia's frame clock.
        val transitioning by remember { derivedStateOf { fade.value < 1f } }
        if (transitioning) {
            PlainSeekTrack(fraction, durationMs, false, Modifier.graphicsLayer { alpha = 1f - fade.value },
                enabled, scrubbing, kind)
        }
        Canvas(Modifier.matchParentSize().graphicsLayer { alpha = fade.value }) {
            drawWaveform(levels, fraction, tokens.seek, active, quiet, scheme.onSurface, scrubbing)
        }
    }
}

// One slot per measured peak. Folio uses fine rules, Frost a slim rounded line, Caelestia
// capsules, Stillwater a bottom-aligned meter, and Nyx quantized square steps.
private fun DrawScope.drawWaveform(
    levels: FloatArray,
    fraction: Float,
    style: SeekStyle,
    active: Color,
    quiet: Color,
    ink: Color,
    scrubbing: Boolean,
) {
    val slot = size.width / Waveform.BARS
    val x = fraction.coerceIn(0f, 1f) * size.width
    val width = slot * when (style) {
        SeekStyle.RULED -> .40f
        SeekStyle.LINE -> .52f
        SeekStyle.WAVY -> .68f
        else -> .76f
    }
    val corner = CornerRadius(if (style == SeekStyle.LINE || style == SeekStyle.WAVY) width / 2f else 0f)
    val range = size.height * .76f
    for (i in levels.indices) {
        val center = (i + .5f) * slot
        val scaled = .08f + .92f * levels[i]
        val h = range * if (style == SeekStyle.CELLS) (scaled * 8).roundToInt() / 8f else scaled
        val top = if (style == SeekStyle.METER) (size.height + range) / 2 - h else (size.height - h) / 2
        drawRoundRect(if (center <= x) active else quiet, Offset(center - width / 2, top), Size(width, h), corner)
    }
    if (scrubbing || style == SeekStyle.WAVY) {
        val w = minOf(size.width, (if (scrubbing) 4 else 3).dp.toPx())
        val left = (x - w / 2).coerceIn(0f, size.width - w)
        drawRoundRect(ink, Offset(left, 0f), Size(w, size.height), CornerRadius(w / 2))
    } else if (style == SeekStyle.RULED || style == SeekStyle.LINE) {
        drawCircle(active, 3.dp.toPx(), Offset(x, size.height / 2))
    }
}

@Composable
private fun PlainSeekTrack(
    fraction: Float,
    durationMs: Long?,
    isPlaying: Boolean,
    modifier: Modifier,
    enabled: Boolean,
    scrubbing: Boolean,
    kind: SeekKind,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val scheme = palette.scheme
    val measurer = rememberTextMeasurer()
    val numeralStyle = TextStyle(fontFamily = tokens.display, fontStyle = FontStyle.Italic, fontSize = 10.sp, color = scheme.onSurfaceVariant)
    val waving = tokens.seek == SeekStyle.WAVY && kind != SeekKind.Level && durationMs != null
    var phase by remember { mutableFloatStateOf(0f) }
    if (waving && isPlaying && enabled) {
        LaunchedEffect(Unit) {
            var last = withInfiniteAnimationFrameMillis { it }
            while (true) {
                withInfiniteAnimationFrameMillis { now ->
                    phase = (phase + (now - last) / WavePeriodMs) % 1f
                    last = now
                }
            }
        }
    }
    val nyxSpacing = LocalNyxSpacing.current
    val nyxGrid = if (tokens.seek == SeekStyle.CELLS) rememberNyxGridBrush() else null
    val alpha = if (enabled) 1f else .38f
    val known = durationMs != null || kind == SeekKind.Level
    val f = fraction.coerceIn(0f, 1f)
    val height = when (kind) {
        SeekKind.Compact -> CompactSeekHeight
        SeekKind.Level -> 24.dp
        SeekKind.Progress -> tokens.seek.progressHeight
    }
    Canvas(modifier.fillMaxWidth().height(height)) {
        when (tokens.seek) {
            SeekStyle.CELLS -> {
                // Nyx cell meter: 2 cells tall (1 cell in compact bar), snapped to whole cells
                // under the 1 px black screen-door grid so a value never shows a cut cell.
                val cell = nyxSpacing.cellPx
                val barHeight = if (kind == SeekKind.Compact) cell else cell * 2f
                val totalCells = (size.width / cell).toInt().coerceAtLeast(1)
                val barWidth = totalCells * cell
                val top = ((size.height - barHeight) / 2f).roundToInt().toFloat()
                val litCells = if (known) (f * totalCells).toInt().coerceIn(0, totalCells) else 0
                val radius = CornerRadius(2f, 2f)
                val clip = Path().apply {
                    addRoundRect(RoundRect(Rect(Offset(0f, top), Size(barWidth, barHeight)), radius))
                }
                clipPath(clip) {
                    drawRect(NyxLightTokens.meterTrack, Offset(0f, top), Size(barWidth, barHeight))
                    if (litCells > 0) {
                        val litWidth = litCells * cell
                        val endColor = if (kind == SeekKind.Level && f > 0.9f) {
                            NyxLightTokens.meterWarn
                        } else {
                            NyxLightTokens.meterEnd
                        }
                        val fillAlpha = if (enabled || kind == SeekKind.Level) 1f else 0.55f
                        drawRect(
                            brush = Brush.horizontalGradient(
                                listOf(
                                    NyxLightTokens.meterStart.copy(alpha = fillAlpha),
                                    endColor.copy(alpha = fillAlpha),
                                ),
                                startX = 0f,
                                endX = litWidth,
                            ),
                            topLeft = Offset(0f, top),
                            size = Size(litWidth, barHeight),
                        )
                    }
                    translate(0f, top) {
                        drawRect(requireNotNull(nyxGrid), Offset.Zero, Size(barWidth, barHeight))
                    }
                    if (scrubbing && known) {
                        val edgeX = (litCells * cell).coerceIn(1f, barWidth - 2f)
                        drawRect(NyxLightTokens.highlight, Offset(edgeX - 1f, top), Size(2f, barHeight))
                    }
                }
            }
            SeekStyle.RULED -> {
                val baseY = if (kind == SeekKind.Progress) 12.dp.toPx() else size.height / 2
                drawLine(palette.rule, Offset(0f, baseY), Offset(size.width, baseY), 1.dp.toPx())
                if (!known) return@Canvas
                val ink = scheme.onBackground.copy(alpha = alpha)
                if (kind == SeekKind.Progress && durationMs != null && durationMs > 0) {
                    drawRuledTicks(durationMs, baseY, palette.rule, ink) { minute, x ->
                        val layout = measurer.measure(minute.toString(), numeralStyle)
                        drawText(layout, topLeft = Offset(x - layout.size.width / 2f, baseY + 9.dp.toPx()))
                    }
                }
                val x = f * size.width
                drawLine(ink, Offset(0f, baseY), Offset(x, baseY), (if (kind == SeekKind.Compact) 2f else 2.5f).dp.toPx(), StrokeCap.Butt)
                val dot = if (kind == SeekKind.Level) ink else scheme.primary.copy(alpha = alpha)
                val radius = (if (scrubbing) 6f else if (kind == SeekKind.Compact) 3f else 4.5f).dp.toPx()
                drawCircle(dot, radius, Offset(x, baseY))
            }
            SeekStyle.METER -> {
                val thickness = (if (kind == SeekKind.Compact) 5.dp else 10.dp).toPx()
                val origin = Offset(0f, (size.height - thickness) / 2)
                val corner = CornerRadius(2.dp.toPx())
                drawRoundRect(Stillwater.track, origin, Size(size.width, thickness), corner)
                if (!known || f <= 0f) return@Canvas
                val width = size.width * f
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Stillwater.glass, Stillwater.tide), endX = width),
                    origin, Size(width, thickness), corner,
                )
                if (scrubbing) drawCircle(Stillwater.peach, thickness * .75f, Offset(width, size.height / 2))
            }
            SeekStyle.LINE -> {
                // Frost: a hairline track with an ink run, as on the shell's Media page. The run
                // keeps full ink while seeking is unavailable (a restored track not yet loaded):
                // where playback stands is still news, and the volume bar beside it is never dimmed.
                val y = size.height / 2
                val stroke = (if (kind == SeekKind.Compact) 3f else 4f).dp.toPx()
                drawLine(palette.rule, Offset(stroke / 2, y), Offset(size.width - stroke / 2, y), stroke, StrokeCap.Round)
                if (!known) return@Canvas
                val ink = scheme.onBackground
                val x = (f * size.width).coerceIn(stroke / 2, size.width - stroke / 2)
                drawLine(ink, Offset(stroke / 2, y), Offset(x, y), stroke, StrokeCap.Round)
                val radius = (if (scrubbing) 8f else if (kind == SeekKind.Compact) 4f else 6f).dp.toPx()
                drawCircle(ink, radius, Offset(x, y))
            }
            SeekStyle.WAVY -> {
                val stroke = (if (kind == SeekKind.Compact) 3 else 4).dp.toPx()
                val y = size.height / 2
                val rest = scheme.secondaryContainer.copy(alpha = if (enabled) 1f else .5f)
                if (!known) {
                    drawLine(rest, Offset(stroke / 2, y), Offset(size.width - stroke / 2, y), stroke, StrokeCap.Round)
                    return@Canvas
                }
                val active = scheme.primary.copy(alpha = alpha)
                val handleW = (if (kind == SeekKind.Compact) 3 else 4).dp.toPx()
                val handleH = when (kind) {
                    SeekKind.Compact -> CompactSeekHeight.toPx(); SeekKind.Level -> 24.dp.toPx(); SeekKind.Progress -> 36.dp.toPx()
                } * if (scrubbing) 1f else .9f
                val gap = 4.dp.toPx()
                val x = f * size.width
                val playedEnd = x - handleW / 2 - gap
                if (playedEnd > stroke / 2) {
                    if (waving) drawWave(active, stroke / 2, playedEnd, y, stroke, phase)
                    else drawLine(active, Offset(stroke / 2, y), Offset(playedEnd, y), stroke, StrokeCap.Round)
                }
                val restStart = x + handleW / 2 + gap
                if (restStart < size.width - stroke / 2) {
                    drawLine(rest, Offset(restStart + stroke / 2, y), Offset(size.width - stroke / 2, y), stroke, StrokeCap.Round)
                }
                drawCircle(active, stroke / 2, Offset(size.width - stroke / 2, y))
                drawRoundRect(active, Offset(x - handleW / 2, y - handleH / 2), Size(handleW, handleH), CornerRadius(handleW / 2))
            }
        }
    }
}

private inline fun DrawScope.drawRuledTicks(
    durationMs: Long,
    baseY: Float,
    rule: Color,
    ink: Color,
    numeral: DrawScope.(minute: Int, x: Float) -> Unit,
) {
    val seconds = durationMs / 1000f
    val pxPerSecond = size.width / seconds
    val step = listOf(30, 60, 300, 600, 1800).first { it * pxPerSecond >= 6.dp.toPx() || it == 1800 }
    val labelEvery = listOf(1, 2, 5, 10, 15, 30, 60).first { it * 60 * pxPerSecond >= 30.dp.toPx() || it == 60 }
    var t = step
    while (t < seconds) {
        val x = t * pxPerSecond
        val minute = t % 60 == 0
        val half = (if (minute) 6 else 3).dp.toPx()
        drawLine(if (minute) ink.copy(alpha = ink.alpha * .7f) else rule, Offset(x, baseY - half), Offset(x, baseY + half), 1.dp.toPx())
        if (minute && (t / 60) % labelEvery == 0) numeral(t / 60, x)
        t += step
    }
}

private fun DrawScope.drawWave(color: Color, start: Float, end: Float, y: Float, stroke: Float, phase: Float) {
    val wavelength = 28.dp.toPx()
    val amplitude = 3.dp.toPx()
    val path = Path()
    var x = start
    val stepPx = 1.5f
    path.moveTo(x, y)
    while (x <= end) {
        val ramp = ((x - start) / wavelength).coerceIn(0f, 1f)
        val offset = sin(((x / wavelength) - phase) * 2 * PI).toFloat() * amplitude * ramp
        path.lineTo(x, y + offset)
        x += stepPx
    }
    drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round))
}

/**
 * Material [Slider] with the skin's [SeekTrack] in its track slot, so keyboard, focus, drag and
 * accessibility semantics stay Material's own. The thumb is an invisible spacer sized like the
 * drawn handle so the playhead lines up with the touch target.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    durationMs: Long? = null,
    isPlaying: Boolean = false,
    kind: SeekKind = SeekKind.Progress,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
    waveform: Waveform? = null,
) {
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val palette = LocalKainosPalette.current
    val focusOutline = if (focused) {
        Modifier.border(2.dp, palette.scheme.primary, LocalSkinTokens.current.rounding.full)
    } else Modifier
    val wavy = LocalSkinTokens.current.seek == SeekStyle.WAVY
    val thumb: Dp = if (wavy) 4.dp else 12.dp
    val trackHeight = if (kind == SeekKind.Level) 24.dp else 36.dp
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.then(focusOutline),
        thumb = { Spacer(Modifier.size(thumb, trackHeight)) },
        track = { state ->
            val range = state.valueRange
            val span = range.endInclusive - range.start
            SeekTrack(
                fraction = if (span > 0f) (state.value - range.start) / span else 0f,
                durationMs = durationMs,
                isPlaying = isPlaying,
                enabled = enabled,
                scrubbing = dragged || pressed || focused,
                kind = kind,
                waveform = waveform,
            )
        },
    )
}

/** The quiet rail on its own, for unknown durations: same footprint as [SkinSlider]. */
@Composable
fun QuietSeekRail(modifier: Modifier = Modifier) {
    SeekTrack(0f, durationMs = null, isPlaying = false, modifier = modifier, enabled = false)
}
