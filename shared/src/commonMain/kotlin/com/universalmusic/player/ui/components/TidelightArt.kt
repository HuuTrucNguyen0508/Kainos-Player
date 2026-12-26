package com.universalmusic.player.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.universalmusic.player.ui.theme.TideNight
import com.universalmusic.player.ui.theme.isTidelight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.ui.theme.LocalSkinTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay

internal enum class CoverFit { Panorama, Framed, Landscape }

// Sharpness is judged per dp, not per pixel: at 3.75x a 640 px Spotify cover is 44% of the
// screen's pixels, yet looks as sharp as it does on a 2x screen.
private const val MIN_PX_PER_DP = 1.24f

/** The widest a small picture is drawn, in dp per source pixel. */
private const val FRAMED_DP_PER_PX = .65f

/** [targetDp] is the header's width in dp. */
internal fun coverFit(width: Int, height: Int, targetDp: Float): CoverFit = when {
    width <= 0 || height <= 0 -> CoverFit.Landscape
    width.toFloat() / height !in .78f..1.25f || minOf(width, height) < targetDp * MIN_PX_PER_DP -> CoverFit.Framed
    else -> CoverFit.Panorama
}

// Read only at visibility boundaries, never on every drag frame. A drag needs one
// picture in each layer. Only the unobstructed layer can retain a second frame.
internal enum class TideCoverLayer { Page, Dragging, Player }
internal val LocalTideCoverLayer = compositionLocalOf<State<TideCoverLayer>?> { null }
internal val LocalPlayingId = compositionLocalOf<String?> { null }
internal val TideStatus = Color(0xFF17152C)
internal val TideScrim = Color(0xB0120F26)
internal val TideCurve = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

/** A frame owns both its image and its light. A third skip cancels the outgoing fade. */
private data class CoverFrame(val painter: Painter?, val fit: CoverFit, val tint: Color?, val url: String? = null)

@Composable
internal fun TideArtwork(art: Artwork?, modifier: Modifier, player: Boolean = false) {
    val layer = LocalTideCoverLayer.current?.value
    if (!player && layer == TideCoverLayer.Player) return
    val context = LocalPlatformContext.current
    val motion = LocalSkinTokens.current.motion.slowEffects
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.clipToBounds()) {
        val target = constraints.maxWidth.coerceIn(1, 1440)
        val targetDp = maxWidth.value
        var front by remember { mutableStateOf(CoverFrame(null, CoverFit.Landscape, null)) }
        var back by remember { mutableStateOf<CoverFrame?>(null) }
        val opacity = remember { Animatable(1f) }
        val dragging by rememberUpdatedState(layer == TideCoverLayer.Dragging)
        LaunchedEffect(dragging) {
            if (dragging) back = null
        }
        // A slow source or a burst of skips must not leave the wrong cover behind the title.
        val stale = front.url != null && front.url != art?.url
        LaunchedEffect(front.url, stale) {
            if (stale) {
                delay(400)
                front = CoverFrame(null, CoverFit.Landscape, null)
            }
        }
        LaunchedEffect(art?.url, target, targetDp) {
            back = null
            val url = art?.url
            val incoming = if (url == null) null else try {
                // A distinct cache size prevents an unsampled row thumbnail winning the request.
                // INEXACT avoids upsampling a small original before we can measure it.
                val request = ImageRequest.Builder(context).data(url).size(target).scale(Scale.FIT)
                    .softwareArtwork().memoryCacheKeyExtra("tidelight", target.toString()).precision(Precision.INEXACT).build()
                val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
                image?.let {
                    val painter = it.asPainter(context)
                    val tint = ArtworkTintCache.get(url) ?: withContext(Dispatchers.Default) {
                        runCatching { characteristicColor(painter) }.getOrNull()
                    }?.also { color -> ArtworkTintCache.put(url, color) }
                    CoverFrame(painter, coverFit(it.width, it.height, targetDp), tint, url)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            opacity.snapTo(1f)
            val next = incoming ?: CoverFrame(null, CoverFit.Landscape, null)
            if (!dragging && front.painter !== next.painter) back = front
            front = next
            if (back == null) return@LaunchedEffect
            opacity.animateTo(0f, tween(motion.durationMs, easing = motion.easing))
            back = null
        }
        @Composable fun Frame(frame: CoverFrame, layer: Modifier) {
            val light = albumLightColor(frame.tint ?: scheme.primary, scheme)
            Box(layer.tideLandscape(light), contentAlignment = Alignment.Center) {
                val painter = frame.painter ?: return@Box
                if (frame.fit == CoverFit.Panorama) {
                    Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        listOf(light.copy(alpha = .16f), Color.Transparent, light.copy(alpha = .24f)),
                    )))
                } else {
                    val size = painter.intrinsicSize
                    val width = (size.width * FRAMED_DP_PER_PX).dp
                    val frameShape = RoundedCornerShape(14.dp)
                    Image(painter, null, Modifier.offset(y = if (player) 12.dp else (-29).dp)
                        .widthIn(max = minOf(width, this@BoxWithConstraints.maxWidth * .77f)).heightIn(max = this@BoxWithConstraints.maxHeight * if (player) .55f else .31f)
                        .aspectRatio(size.width / size.height).shadow(10.dp, frameShape).clip(frameShape),
                        contentScale = ContentScale.Fit)
                }
            }
        }
        Frame(front, Modifier.matchParentSize())
        if (!dragging) back?.let { Frame(it, Modifier.matchParentSize().graphicsLayer { alpha = opacity.value }) }
    }
}

/** Draw the horizon once per size and colour. No bitmap expansion or blur in scroll frames. */
internal fun Modifier.tideLandscape(light: Color) = drawWithCache {
    val w = size.width
    val h = size.height
    val night = TideNight
    val sun = Offset(.67f * w, .4f * h)
    val sky = Brush.verticalGradient(0f to night, .32f to lerp(night, light, .46f),
        .56f to Color(0xFFFFB886), .565f to light, 1f to night)
    val glow = Brush.radialGradient(listOf(Color(0xFFFFCA89), Color.Transparent), sun, w * .44f + 1f)
    val ridges = List(4) { i ->
        val y = h * (.35f + .11f * i)
        Path().apply {
            moveTo(0f, y)
            cubicTo(w * .3f, y - .12f*h, w * .4f, y + .44f*h, w, y + h * (.04f - i * .03f))
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
    }
    onDrawBehind {
        drawRect(sky)
        drawRect(glow)
        drawCircle(Color(0xFFFFE6B5), minOf(w, h) * .112f, sun)
        ridges.forEachIndexed { index, path ->
            drawPath(path, lerp(night, light, .52f - index * .16f).copy(alpha = .83f))
        }
    }
}

/** Fade outside the measured text bounds. Inside them even a white cover stays readable. */
internal fun Modifier.tideShade(top: Boolean) = drawWithCache {
    val reach = 42.dp.toPx()
    val brush = if (top) Brush.verticalGradient(0f to TideStatus,
        size.height / (size.height + reach) to TideScrim, 1f to Color.Transparent, endY = size.height + reach)
        else Brush.verticalGradient(listOf(Color.Transparent, TideScrim), -reach, 0f)
    onDrawBehind {
        drawRect(brush, Offset(0f, if (top) 0f else -reach), size.copy(height = size.height + reach))
    }
}

internal fun Modifier.tideGround(accent: Color, ground: Color, dark: Boolean) = drawWithCache {
    val sky = Brush.verticalGradient(listOf(accent, ground), endY = 250.dp.toPx())
    val glow = Brush.radialGradient(listOf(if (dark) Color(0x70683F36) else Color(0x8AFFDFBD), Color.Transparent),
        Offset(size.width * .91f, 20.dp.toPx()), 220.dp.toPx())
    onDrawBehind {
        drawRect(sky)
        drawRect(glow)
    }
}

@Composable
internal fun Modifier.tidePress(interaction: MutableInteractionSource, amount: Float): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) amount else 1f, tween(if (pressed) 75 else 160))
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

internal val TideFieldShape = RoundedCornerShape(50)

@Composable
internal fun Modifier.tideField() = if (isTidelight()) shadow(5.dp, TideFieldShape) else this

@Composable
internal fun tideFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedBorderColor = Color.Transparent,
)
