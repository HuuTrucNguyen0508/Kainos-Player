package com.universalmusic.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.ui.theme.TideCream
import com.universalmusic.player.ui.theme.TidePeach

@Composable
internal fun TideMini(
    title: String, artist: String, artwork: Artwork?, provider: String?, pause: Boolean, buffering: Boolean,
    modifier: Modifier, open: () -> Unit, toggle: () -> Unit, next: () -> Unit, canSkip: Boolean,
    progress: () -> Float, coverBounds: (Rect) -> Unit, buttonBounds: (Rect) -> Unit,
) {
    val light = rememberAlbumLight(artwork?.url)
    val night = Color(0xFF241D38)
    val press = remember { MutableInteractionSource() }
    Surface(onClick = open, interactionSource = press, modifier = modifier.tidePress(press, .975f), shape = RoundedCornerShape(22.dp),
        shadowElevation = 8.dp, color = night, contentColor = TideCream) {
        Column(Modifier.drawBehind {
            drawRect(Brush.horizontalGradient(listOf(lerp(night, light.value, .085f), night)))
        }) {
            Row(Modifier.fillMaxWidth().padding(start = 11.dp, end = 6.dp, top = 9.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ArtworkImage(artwork, title, Modifier.size(45.dp).onGloballyPositioned { coverBounds(it.boundsInRoot()) },
                    shape = RoundedCornerShape(13.dp), retainWhileLoading = true)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(artist, provider).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFFF1DADA),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.onGloballyPositioned { buttonBounds(it.boundsInRoot()) }) {
                    Surface(onClick = toggle, modifier = Modifier.size(48.dp), shape = CircleShape,
                        color = TideCream, contentColor = night) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(if (pause) Icons.Default.Pause else Icons.Default.PlayArrow, if (pause) "Pause" else "Play")
                        }
                    }
                    IconButton(onClick = next, enabled = canSkip) { Icon(Icons.Default.SkipNext, "Next") }
                }
            }
            val rail = Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(3.dp)
            if (buffering) LinearProgressIndicator(rail, color = TidePeach)
            else Box(rail.background(TideCream.copy(alpha = .24f)).drawBehind {
                drawRect(TidePeach, size = Size(size.width * progress().coerceIn(0f, 1f), size.height))
            })
        }
    }
}
