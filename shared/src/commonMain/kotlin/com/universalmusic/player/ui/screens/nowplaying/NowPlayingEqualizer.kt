package com.universalmusic.player.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.playback.EqBands
import com.universalmusic.player.domain.playback.EqCurve
import com.universalmusic.player.domain.playback.PeakingEq
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.LocalKainosPalette
import kotlinx.coroutines.Job
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/** Plain-language state of a track's curve, shown under the panel title. */
internal fun equalizerStatusLine(mode: EqMode, enabled: Boolean): String = when {
    !enabled -> "Per-track EQ is off, so every file plays flat."
    mode == EqMode.CUSTOM -> "Your curve for this track."
    mode == EqMode.AUTO -> "Tuned to this track from an analysis of its sound."
    else -> "Not analysed yet. Your desktop analyses local files in the background; edit to set your own."
}

internal fun formatEqGain(gainDb: Double): String = when {
    gainDb > 0 -> "+${formatHalf(gainDb)}"
    gainDb < 0 -> "−${formatHalf(-gainDb)}"
    else -> "0"
}

private fun formatHalf(value: Double): String {
    val halves = (value * 2).roundToInt()
    return if (halves % 2 == 0) "${halves / 2}" else "${halves / 2}.5"
}

@Composable
internal fun EqualizerDialog(
    location: String,
    title: String,
    enabled: Boolean,
    observe: () -> kotlinx.coroutines.flow.Flow<com.universalmusic.player.domain.playback.TrackEq?>,
    preview: (String, EqCurve) -> Unit,
    save: (String, EqCurve?) -> Job,
    onEnabledChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val uiScope = rememberCoroutineScope()
    val presenter = remember(location) { EqualizerPresenter(location, observe(), preview, save, uiScope) }
    val ui by presenter.state.collectAsState()
    DisposableEffect(presenter) { onDispose { presenter.settle() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Equalizer") },
        text = {
            Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(
                    equalizerStatusLine(ui.mode, enabled),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                key(location) {
                    EqualizerCurveEditor(
                        curve = ui.curve,
                        auto = ui.auto?.takeIf { ui.mode == EqMode.CUSTOM },
                        active = enabled,
                        onBand = presenter::setBand,
                        onSettle = presenter::settle,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(
                        "Use per-track EQ",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = enabled, onCheckedChange = onEnabledChange)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = presenter::resetToAuto, enabled = ui.mode == EqMode.CUSTOM) { Text("Reset to auto") }
        },
    )
}

private const val RANGE_DB = EqCurve.MAX_GAIN_DB

/**
 * Ten bands as columns over one canvas. The line is the curve's real response (the same filters
 * the player runs), drawn through a handle per band; a custom curve shows the analysed one faintly
 * behind it. Drag or tap a column to set its band; arrow keys move a focused band by 0.5 dB.
 */
@Composable
private fun EqualizerCurveEditor(
    curve: EqCurve,
    auto: EqCurve?,
    active: Boolean,
    onBand: (Int, Double) -> Unit,
    onSettle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = LocalKainosPalette.current.accent(Accents.equalizer, AccentUse.Text)
    val lineColor = if (active) accent else scheme.onSurfaceVariant
    val currentCurve by rememberUpdatedState(curve)
    var focusedBand by remember { mutableIntStateOf(-1) }
    var heldBand by remember { mutableStateOf(-1) }
    Column(modifier) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(184.dp)) {
            val columnWidthPx = constraints.maxWidth.toFloat() / EqBands.COUNT
            val heightPx = constraints.maxHeight.toFloat()
            val inset = 14f
            fun gainAt(y: Float): Double = (RANGE_DB - (y - inset) / (heightPx - 2 * inset) * 2 * RANGE_DB).coerceIn(-RANGE_DB, RANGE_DB)
            fun bandAt(x: Float): Int = floor(x / columnWidthPx).toInt().coerceIn(0, EqBands.COUNT - 1)
            Canvas(
                Modifier.fillMaxWidth().fillMaxHeight()
                    .pointerInput(Unit) {
                        detectTapGestures { offset -> onBand(bandAt(offset.x), gainAt(offset.y)); onSettle() }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset -> heldBand = bandAt(offset.x); onBand(heldBand, gainAt(offset.y)) },
                            onDragEnd = { heldBand = -1; onSettle() },
                            onDragCancel = { heldBand = -1; onSettle() },
                        ) { change, _ ->
                            // The band chosen at the start stays held, so a wandering finger never jumps bands.
                            if (heldBand >= 0) onBand(heldBand, gainAt(change.position.y))
                        }
                    },
            ) {
                drawGuides(inset, scheme.outlineVariant)
                auto?.let { drawResponse(it, inset, scheme.onSurfaceVariant.copy(alpha = 0.45f), dashed = true) }
                drawResponse(curve, inset, lineColor, dashed = false)
                curve.gainsDb.forEachIndexed { band, gain ->
                    val center = Offset(columnWidthPx * (band + 0.5f), yFor(gain, inset))
                    val emphasised = band == heldBand || band == focusedBand
                    if (emphasised) drawCircle(lineColor.copy(alpha = 0.22f), radius = 18f, center = center)
                    drawCircle(scheme.surface, radius = if (emphasised) 9f else 7f, center = center)
                    drawCircle(lineColor, radius = if (emphasised) 9f else 7f, center = center, style = Stroke(width = 3f))
                }
            }
            // One focusable, screen-reader-visible slider per band, laid over its column.
            Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                for (band in 0 until EqBands.COUNT) {
                    val gain = curve.gainsDb[band]
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .onFocusChanged { if (it.isFocused) focusedBand = band else if (focusedBand == band) focusedBand = -1 }
                            .onKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                                val step = when (event.key) {
                                    Key.DirectionUp -> 0.5
                                    Key.DirectionDown -> -0.5
                                    else -> return@onKeyEvent false
                                }
                                onBand(band, currentCurve.gainsDb[band] + step)
                                onSettle()
                                true
                            }
                            .focusable()
                            .semantics {
                                contentDescription = "${EqBands.label(band)} hertz band"
                                stateDescription = "${formatEqGain(gain)} decibels"
                                progressBarRangeInfo = ProgressBarRangeInfo(gain.toFloat(), (-RANGE_DB).toFloat()..RANGE_DB.toFloat(), steps = 47)
                                setProgress { target -> onBand(band, target.toDouble()); onSettle(); true }
                            },
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            for (band in 0 until EqBands.COUNT) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        formatEqGain(curve.gainsDb[band]),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (curve.gainsDb[band] == 0.0) scheme.onSurfaceVariant else scheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                    Text(
                        EqBands.label(band),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun DrawScope.yFor(gainDb: Double, inset: Float): Float =
    (inset + (RANGE_DB - gainDb) / (2 * RANGE_DB) * (size.height - 2 * inset)).toFloat()

/** The 0 dB line solid, ±6 dB faint, so a band's height reads at a glance. */
private fun DrawScope.drawGuides(inset: Float, color: Color) {
    drawLine(color, Offset(0f, yFor(0.0, inset)), Offset(size.width, yFor(0.0, inset)), strokeWidth = 2f)
    for (gain in listOf(-6.0, 6.0)) {
        drawLine(color.copy(alpha = 0.45f), Offset(0f, yFor(gain, inset)), Offset(size.width, yFor(gain, inset)), strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
    }
}

/** The cascade's magnitude across the panel, with each band centre under its column centre. */
private fun DrawScope.drawResponse(curve: EqCurve, inset: Float, color: Color, dashed: Boolean) {
    val filters = PeakingEq.cascade(curve, RESPONSE_SAMPLE_RATE)
    val columnWidth = size.width / EqBands.COUNT
    val path = Path()
    val steps = 160
    for (step in 0..steps) {
        val x = size.width * step / steps
        val hz = EqBands.centresHz[0] * 2.0.pow(x / columnWidth - 0.5)
        val db = filters.sumOf { it.magnitudeDb(hz.coerceAtMost(RESPONSE_SAMPLE_RATE * 0.49), RESPONSE_SAMPLE_RATE) }
        val y = yFor(db.coerceIn(-RANGE_DB, RANGE_DB), inset)
        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(
        width = if (dashed) 2f else 4f,
        cap = StrokeCap.Round,
        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null,
    ))
}

private const val RESPONSE_SAMPLE_RATE = 48_000.0
