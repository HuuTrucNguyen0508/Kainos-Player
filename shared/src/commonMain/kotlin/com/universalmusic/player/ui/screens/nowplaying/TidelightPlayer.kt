package com.universalmusic.player.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.universalmusic.player.ui.LocalPlayerSheet
import com.universalmusic.player.ui.components.*
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.TideCream

@Composable
internal fun TidePlayer(
    ui: NowPlayingUiState, presenter: NowPlayingPresenter, actions: TrackActionsPresenter?,
    scroll: ScrollState, canSkip: Boolean, onClose: (() -> Unit)?, onQueue: () -> Unit,
    onSleep: () -> Unit, onEq: (() -> Unit)?, eqOn: Boolean,
    above: @Composable ColumnScope.() -> Unit = {},
    below: @Composable ColumnScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val sheet = LocalPlayerSheet.current
    val track = ui.now.track
    val type = MaterialTheme.typography
    BoxWithConstraints(Modifier.fillMaxSize().background(scheme.background)) {
        val viewport = constraints.maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            // Reserve the controls' actual height before sizing the picture, including scaled text
            // and wrapped station explanations. Everything scrolls in a short window.
            Layout(content = {
                Box {
                    if (sheet == null || sheet.state.visible) {
                        val lift = if (sheet == null) Modifier else with(sheet) { Modifier.liftCover() }
                        Box(Modifier.fillMaxSize().then(if (sheet == null) Modifier else Modifier.onGloballyPositioned(sheet::measureCover))) {
                            TideArtwork(track?.artwork, Modifier.fillMaxSize().then(lift), player = true)
                        }
                    }
                    CompositionLocalProvider(LocalContentColor provides TideCream) {
                        Row(Modifier.fillMaxWidth().tideShade(true).padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            if (onClose != null) IconButton(onClick = onClose) {
                                Icon(Icons.Default.KeyboardArrowDown, "Close now playing")
                            } else Spacer(Modifier.size(48.dp))
                            Text("Now playing", style = type.titleSmall)
                            if (track != null && actions != null) {
                                var open by remember(ui.trackIdentity) { mutableStateOf(false) }
                                TrackActionsMenuButton(track, actions, open, { open = it })
                            } else Spacer(Modifier.size(48.dp))
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().clip(TideCurve).background(scheme.background)
                    .padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.padding(vertical = 10.dp).size(38.dp, 4.dp)
                        .background(scheme.outlineVariant, RoundedCornerShape(50)))
                    above()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(track?.title ?: "Nothing playing", Modifier.weight(1f), style = type.headlineLarge,
                            lineHeight = 36.sp, letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        AccentToggle(ui.now.favorite, playerAction({ track?.let(presenter::toggleFavorite) }, ui.now.favorite),
                            Accents.heart, if (ui.now.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            if (ui.now.favorite) "Remove from favorites" else "Add to favorites", enabled = track != null)
                    }
                    if (track == null) {
                        Text("Pick a track from Home, Search, or Library", style = type.bodyMedium)
                    } else {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically) {
                            val artists = actions?.artistPages(track).orEmpty()
                            track.artists.filter { it.name.isNotBlank() }.forEachIndexed { index, artist ->
                                if (index > 0) Text(", ")
                                val link = artist.page()
                                Box(Modifier.then(if (artists.isNotEmpty()) Modifier.clickable { actions?.goTo(link) } else Modifier)
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.CenterStart) {
                                    Text(artist.name, style = type.titleSmall)
                                }
                            }
                            track.album?.title?.takeIf(String::isNotBlank)?.let { album ->
                                Text("  ·  ")
                                val page = actions?.albumPage(track)
                                Box(Modifier.then(if (page != null) Modifier.clickable { actions.goTo(page) } else Modifier)
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.CenterStart) {
                                    Text(album, style = type.bodyMedium, color = scheme.onSurfaceVariant)
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth()) { TrackRadioReason(track, ui.queue) }
                    }
                    NowPlayingProgress(presenter.nowPlaying, presenter::seekTo)
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        val width = maxWidth.coerceIn(264.dp, 440.dp)
                        Row(Modifier.align(Alignment.Center).horizontalScroll(rememberScrollState()).width(width),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            AccentToggle(ui.shuffle.on, playerAction(presenter::toggleShuffle, ui.shuffle.on),
                                Accents.shuffle, Icons.Default.Shuffle, ui.shuffle.contentDescription)
                            IconButton(playerAction(presenter::skipToPrevious), enabled = track != null) {
                                Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(34.dp))
                            }
                            PlayButton(ui.now.isPlaying || ui.now.buffering, playerAction(presenter::togglePlayPause), enabled = track != null)
                            IconButton(playerAction(presenter::skipToNext), enabled = canSkip) {
                                Icon(Icons.Default.SkipNext, "Next", Modifier.size(34.dp))
                            }
                            AccentToggle(ui.repeat.active, playerAction(presenter::cycleRepeat), Accents.repeat,
                                if (ui.repeat.one) Icons.Default.RepeatOne else Icons.Default.Repeat, ui.repeat.contentDescription)
                        }
                    }
                    NowPlayingVolume(presenter.volume, scheme, presenter::setVolume, presenter::setPlaybackVolume)
                    Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.large)
                        .background(scheme.surfaceVariant), verticalAlignment = Alignment.CenterVertically) {
                        TideTool(Icons.Default.Bedtime, "Sleep",
                            if (ui.sleepTimer.active) "Sleep timer active. Adjust or cancel" else "Set sleep timer",
                            onSleep, track != null || ui.sleepTimer.active)
                        if (onEq != null) TideTool(Icons.Default.GraphicEq, if (eqOn) "EQ" else "EQ off",
                            "Open this track's equalizer", onEq)
                        TideTool(Icons.AutoMirrored.Filled.QueueMusic, "Queue", "Open queue", onQueue)
                    }
                    ui.sleepRemainingLabel?.let { Text(it, style = type.labelMedium, color = scheme.primary) }
                }
            }) { measurables, bounds ->
                val controls = measurables[1].measure(bounds)
                val overlap = 32.dp.roundToPx()
                val height = (viewport - controls.height - (if (ui.now.error == null) 64.dp else 150.dp).roundToPx() + overlap)
                    .coerceIn(178.dp.roundToPx(), 520.dp.roundToPx())
                val art = measurables[0].measure(bounds.copy(minHeight = height, maxHeight = height))
                layout(bounds.maxWidth, height - overlap + controls.height) {
                    art.placeRelative(0, 0)
                    controls.placeRelative(0, height - overlap)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp), content = below)
        }
    }
}

@Composable
private fun RowScope.TideTool(icon: ImageVector, label: String, description: String, click: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.weight(1f).clickable(enabled = enabled, onClick = click).heightIn(min = 52.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, description, Modifier.size(19.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}
