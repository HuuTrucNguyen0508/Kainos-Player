package com.universalmusic.player.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.ui.components.*
import com.universalmusic.player.ui.theme.TideCream

@Composable
internal fun TideHomeHeader(
    focus: SessionFocus?, onOpen: () -> Unit, onPlay: () -> Unit,
    onRewind: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    val track = when (focus) {
        is SessionFocus.Restored -> focus.track
        is SessionFocus.LastPlayed -> focus.track
        null -> null
    }
    // A restored song already has its play button in the mini player.
    val restored = focus as? SessionFocus.Restored
    Box(modifier.fillMaxWidth().clipToBounds()) {
        TideArtwork(track?.artwork, Modifier.matchParentSize())
        CompositionLocalProvider(LocalContentColor provides TideCream) {
            Column {
                Row(Modifier.fillMaxWidth().tideShade(true).padding(horizontal = 20.dp).heightIn(min = 60.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Home", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    if (onRewind != null) {
                        TextButton(onClick = onRewind, colors = ButtonDefaults.textButtonColors(contentColor = TideCream)) {
                            Icon(Icons.Default.History, null, Modifier.size(19.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rewind")
                        }
                    }
                }
                Spacer(Modifier.height(if (track == null) 76.dp else 115.dp))
                Row(Modifier.fillMaxWidth().tideShade(false)
                    .clickable(onClickLabel = if (restored != null) "Open now playing" else null, onClick = onOpen)
                    .padding(start = 20.dp, end = 20.dp, bottom = 46.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        val state = if (restored?.isPlaying == false) "Paused" else focus?.let(::sessionEyebrow)
                        Text(if (state != null && track != null) "$state · ${sessionSourceLabel(track)}".uppercase()
                            else "KAINOS PLAYER", style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.sp, color = Color(0xFFFFE3D3))
                        Text(track?.title ?: "Your music", style = MaterialTheme.typography.headlineLarge,
                            letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(track?.artistLine ?: "Open library", style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (restored == null) {
                        Surface(onClick = onPlay, shape = CircleShape, modifier = Modifier.size(48.dp),
                            color = TideCream, contentColor = Color(0xFF32282B)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(if (track == null) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Default.PlayArrow,
                                    if (track == null) "Open library" else "Play")
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp)
            .background(MaterialTheme.colorScheme.background, TideCurve))
    }
}

@Composable
internal fun TideFavorites(
    favorites: FavoritesSummary, onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier,
    labelledActions: (@Composable () -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val enabled = favorites.count > 0
    // The compact card plays on tap, like the Continue listening covers, so Home shows one play button.
    val cardPlays = labelledActions == null
    Column(modifier.clip(RoundedCornerShape(22.dp))
        .background(Brush.horizontalGradient(listOf(scheme.primaryContainer, scheme.surfaceVariant)))
        .then(if (cardPlays) Modifier.clickable(enabled, onClickLabel = "Play favorites", role = Role.Button, onClick = onPlay) else Modifier)
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).shadow(6.dp, RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(Color(0xFFFF895E), Color(0xFFBA164D)))),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Favorite, null, tint = TideCream)
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text("Favorites", style = MaterialTheme.typography.titleMedium)
                val counts = listOfNotNull(
                    "${favorites.local} local".takeIf { favorites.local > 0 },
                    "${favorites.spotify} Spotify".takeIf { favorites.spotify > 0 },
                    "${favorites.youtube} YouTube".takeIf { favorites.youtube > 0 },
                )
                Text(if (enabled) (listOf(songCount(favorites.count)) + counts).joinToString(" · ")
                    else "Heart a song to save it here",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            if (cardPlays) {
                IconButton(onClick = onShuffle, enabled = enabled) { Icon(Icons.Default.Shuffle, "Shuffle favorites") }
            }
        }
        labelledActions?.invoke()
    }
}

@Composable
internal fun TideRecents(tracks: List<Track>, actions: TrackActionsPresenter?, play: (List<Track>, Int) -> Unit) {
    if (tracks.isEmpty()) return
    SectionRule("Continue listening")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxOf((maxWidth - 24.dp) / 3, 104.dp * LocalDensity.current.fontScale).coerceAtMost(164.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(tracks, key = { index, track -> "$index:${track.canonicalId}" }) { index, track ->
                var menu by remember { mutableStateOf(false) }
                Column(Modifier.width(width).combinedClickable(onClick = { play(tracks, index) },
                    onLongClick = actions?.let { { menu = true } })) {
                    Box {
                        ArtworkImage(track.artwork, track.title, Modifier.size(width).shadow(4.dp, MaterialTheme.shapes.large))
                        if (actions != null) {
                            CompositionLocalProvider(LocalContentColor provides TideCream) {
                                Box(Modifier.align(Alignment.BottomEnd).drawBehind { drawCircle(TideScrim, 16.dp.toPx()) }) {
                                    TrackActionsMenuButton(track, actions, menu, { menu = it })
                                }
                            }
                        }
                    }
                    Text(track.title, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artistLine, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
