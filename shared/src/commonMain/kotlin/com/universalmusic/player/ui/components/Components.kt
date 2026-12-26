package com.universalmusic.player.ui.components

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Radio
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import com.universalmusic.player.ui.theme.isTidelight
import com.universalmusic.player.ui.theme.TideCream
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Precision
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.library.requiresNetworkToPlay
import com.universalmusic.player.domain.model.Album
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.platform.isNetworkAvailable
import com.universalmusic.player.ui.PlayerSheetState
import com.universalmusic.player.ui.miniGestures
import com.universalmusic.player.ui.screens.legendStateWord
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.providerColor
import kotlinx.coroutines.delay

@Composable
private fun rowShape(): Shape = RoundedCornerShape(LocalSkinTokens.current.rounding.normal)

@Composable
private fun artShape(): Shape = RoundedCornerShape(LocalSkinTokens.current.rounding.large)

@Composable
fun ArtworkImage(
    artwork: Artwork?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    seed: String = contentDescription,
    shape: Shape = artShape(),
    precision: Precision? = null,
    retainWhileLoading: Boolean = false,
) {
    if (retainWhileLoading) {
        PlayerArtwork(artwork?.url, contentDescription, seed, modifier.clip(shape), precision)
        return
    }
    var loadFailed by remember(artwork?.url) { mutableStateOf(false) }
    if (artwork == null || loadFailed) {
        PlaceholderArt(seed, modifier.clip(shape))
    } else {
        AsyncImage(
            model = artworkModel(artwork.url, precision),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape),
            onError = { loadFailed = true },
        )
    }
}

@Composable
private fun artworkModel(url: String, precision: Precision?): Any {
    if (precision == null) return url
    val context = LocalPlatformContext.current
    return remember(url, context, precision) {
        ImageRequest.Builder(context).data(url).precision(precision).build()
    }
}

@Composable
private fun PlayerArtwork(url: String?, label: String, seed: String, modifier: Modifier, precision: Precision?) {
    Box(modifier.clearAndSetSemantics { contentDescription = label }) {
        var retained by remember { mutableStateOf<Painter?>(null) }
        var result by remember(url) { mutableStateOf<Painter?>(null) }
        var failed by remember(url) { mutableStateOf(false) }
        if (url == null || failed) {
            SideEffect { retained = null }
            PlaceholderArt(seed, Modifier.matchParentSize())
            return@Box
        }

        val history = remember { CoverHistory() }
        val target = result ?: retained
        CoverBlend(target, seed, history)

        // Coil can draw a memory hit before onSuccess triggers recomposition.
        // Hand off to the blend once it has a painter of its own.
        key(url) {
            AsyncImage(
                model = artworkModel(url, precision),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().drawWithContent {
                    if (target == null && !history.tileDrawn) drawContent()
                    if (target == null && result == null) history.tileDrawn = true
                },
                onSuccess = { result = it.painter },
                onError = { failed = true },
            )
        }
        if (result != null) {
            SideEffect { retained = result }
        } else if (retained != null) {
            // Further skips must not extend the lifetime of the same cover.
            LaunchedEffect(retained) {
                delay(400)
                retained = null
            }
        }
    }
}

private class CoverLayer(val painter: Painter?, val seed: String)

private class CoverHistory {
    var tileDrawn = false
    var last: CoverLayer? = null
    var fading = mutableStateListOf<CoverLayer>()
}

@Composable
private fun BoxScope.CoverBlend(target: Painter?, seed: String, history: CoverHistory) {
    val motion = LocalSkinTokens.current.motion.effects
    val current = remember(target, seed) { CoverLayer(target, seed) }
    val outgoing = remember(target) {
        val last = history.last
        val layers = when {
            motion.durationMs == 0 || last == null -> emptyList()
            last.painter == null && !history.tileDrawn -> emptyList()
            else -> listOf(last) + history.fading
        }
        layers.toMutableStateList()
    }
    SideEffect {
        history.last = current
        history.fading = outgoing
    }

    CoverImage(target, seed, Modifier.matchParentSize())
    // Keep earlier layers at their current opacity and let each finish its own fade.
    for (layer in outgoing) key(layer) {
        val opacity = remember { Animatable(1f) }
        LaunchedEffect(layer) {
            opacity.animateTo(0f, tween(motion.durationMs, easing = motion.easing))
            history.fading.remove(layer)
        }
        CoverImage(layer.painter, layer.seed, Modifier.matchParentSize().graphicsLayer { alpha = opacity.value })
    }
}

@Composable
private fun CoverImage(painter: Painter?, seed: String, modifier: Modifier) {
    if (painter == null) PlaceholderArt(seed, modifier)
    else Image(painter, null, modifier, contentScale = ContentScale.Crop)
}

@Composable
fun ProviderChips(
    providers: Collection<ProviderId>,
    modifier: Modifier = Modifier,
    available: Collection<ProviderId> = providers,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        providers.distinct().forEach { provider ->
            SourceMark(
                SourceKind.of(provider),
                if (provider in available) provider.displayName else "${provider.displayName}, unavailable",
            )
        }
    }
}

@Composable
fun ProviderStatusRow(
    statuses: Map<ProviderId, ProviderState>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        statuses.forEach { (provider, state) ->
            val tone = when (state) {
                ProviderState.AVAILABLE -> providerColor(provider.displayName)
                ProviderState.LOADING -> MaterialTheme.colorScheme.primary
                ProviderState.RATE_LIMITED -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outline
            }
            Slip {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    SourceMark(SourceKind.of(provider), provider.displayName, showIcon = true)
                    Text(
                        text = legendStateWord(state) ?: "Ready",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state == ProviderState.RATE_LIMITED) tone else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * One track as a ledger line: cover, title and artist, then where it plays from. Offline state is an
 * [AvailabilityMark]; the source is a [SourceMark], so every row carries its colours with a label.
 */
@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
    compact: Boolean = false,
    availability: TrackAvailabilityInfo? = null,
    highlighted: Boolean = false,
    reason: String? = null,
    onLongClick: (() -> Unit)? = null,
    number: Int? = null,
) {
    val tide = isTidelight()
    val artSize = if (compact && !tide) 40.dp else 48.dp
    val folio = LocalSkinTokens.current.skin == Skin.FOLIO
    val nyx = isNyx()
    val status = availability?.status?.takeIf { it != TrackAvailability.AVAILABLE_LOCALLY && it != TrackAvailability.STREAMABLE }
    val needsNetwork = availability == null && track.requiresNetworkToPlay() &&
        remember(track.canonicalId) { !isNetworkAvailable() }
    val source = (track.playableSources().firstOrNull() ?: track.sources.firstOrNull())?.provider
    val table = LocalTrackTable.current
    LedgerRow(modifier = modifier, onClick = onClick, highlighted = highlighted, onLongClick = onLongClick) {
        if (nyx && highlighted) {
            NyxPlayingEqualizer()
        }
        if (tide && table == null) {
            if (number != null) {
                Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                    if (highlighted) Icon(Icons.Default.GraphicEq, "Now playing", tint = MaterialTheme.colorScheme.primary)
                    else Text(number.toString().padStart(2, '0'), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Box {
                    TrackCover(track, artSize, false, source)
                    if (highlighted) Icon(Icons.Default.GraphicEq, "Now playing",
                        Modifier.align(Alignment.BottomEnd).background(TideStatus, CircleShape).padding(2.dp).size(16.dp),
                        tint = TideCream)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                val providers = track.sources.map { it.provider.shortLabel }.distinct().joinToString(" / ")
                Text(listOf(track.artistLine, providers).filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                TrackAvailabilityLines(availability, status, needsNetwork)
                if (reason != null) RadioReasonLine(reason)
            }
            trailing?.invoke()
            return@LedgerRow
        }
        TrackCover(track, if (table != null) TrackTableCoverSize else artSize, folio, source)
        if (table != null) {
            Text(
                track.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(table.titleWidth),
            )
            MutedCell(track.artistLine, Modifier.width(table.artistWidth))
            table.albumWidth?.let {
                if (nyx && highlighted) {
                    Text(
                        track.albumName.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(it),
                    )
                } else {
                    MutedCell(track.albumName.orEmpty(), Modifier.width(it))
                }
            }
            Spacer(Modifier.weight(1f))
            Column(Modifier.width(TrackTableAvailabilityWidth)) {
                TrackAvailabilityLines(availability, status, needsNetwork)
            }
            Box(Modifier.width(TrackTableSourceWidth)) {
                if (source != null) SourceMark(SourceKind.of(source), source.shortLabel)
            }
            TrackTableTrailing(table) { trailing?.invoke() }
        } else if (reason != null) {
            // Let the explanation use the space beneath the menu and drag handle as well.
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StackedTrackCells(track, compact, availability, status, needsNetwork, source, trailing)
                }
                RadioReasonLine(reason)
            }
        } else {
            StackedTrackCells(track, compact, availability, status, needsNetwork, source, trailing)
        }
    }
}

@Composable
private fun RowScope.StackedTrackCells(
    track: Track,
    compact: Boolean,
    availability: TrackAvailabilityInfo?,
    status: TrackAvailability?,
    needsNetwork: Boolean,
    source: ProviderId?,
    trailing: @Composable (() -> Unit)?,
) {
    Column(Modifier.weight(1f)) {
        Text(
            track.title,
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            track.artistLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TrackAvailabilityLines(availability, status, needsNetwork)
    }
    if (!compact && source != null) {
        SourceMark(SourceKind.of(source), source.shortLabel)
    }
    trailing?.invoke()
}

@Composable
internal fun RadioReasonLine(reason: String) {
    if (isTidelight()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(Icons.Default.Radio, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        return
    }
    Text(
        reason,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun TrackCover(track: Track, size: Dp, folio: Boolean, source: ProviderId?) {
    Box {
        ArtworkImage(
            track.artwork, track.title, Modifier.size(size), track.title,
            shape = RoundedCornerShape(LocalSkinTokens.current.rounding.small),
        )
        if (folio && source != null) {
            Box(
                Modifier.align(Alignment.BottomCenter).offset(y = 5.dp).size(16.dp, 2.dp)
                    .background(LocalKainosPalette.current.accent(SourceKind.of(source).slot, AccentUse.Mark)),
            )
        }
    }
}

@Composable
private fun MutedCell(text: String, modifier: Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** The offline mark ("Needs connection", a failed or missing file) and a download's progress line. */
@Composable
private fun TrackAvailabilityLines(
    availability: TrackAvailabilityInfo?,
    status: TrackAvailability?,
    needsNetwork: Boolean,
) {
    if (status != null && availability != null) {
        AvailabilityMark(status, availability.label, Modifier.padding(top = 2.dp))
    } else if (needsNetwork) {
        AvailabilityMark(TrackAvailability.WAITING_FOR_NETWORK, "Needs connection", Modifier.padding(top = 2.dp))
    }
    if (availability?.status == TrackAvailability.DOWNLOADING) {
        val progress = availability.progress
        val color = LocalKainosPalette.current.accent(Accents.downloading, AccentUse.Mark)
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = color,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp),
            )
        } else {
            LinearProgressIndicator(
                color = color,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp),
            )
        }
    }
}

private val ProviderId.shortLabel: String
    get() = when (this) {
        ProviderId.LOCAL -> "Local"
        ProviderId.SPOTIFY -> "Spotify"
        ProviderId.YOUTUBE_MUSIC -> "YouTube"
        ProviderId.SAMPLE -> "Kainos"
    }

@Composable
fun AlbumRow(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    LedgerRow(modifier = modifier, onClick = onClick) {
        ArtworkImage(
            album.artwork, album.title, Modifier.size(48.dp), album.title,
            shape = RoundedCornerShape(LocalSkinTokens.current.rounding.small),
        )
        Column(Modifier.weight(1f)) {
            Text(album.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append(album.artists.joinToString { it.name })
                    if (album.tracks.isNotEmpty()) {
                        if (isNotEmpty()) append(", ")
                        append("${album.tracks.size} tracks")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}

/**
 * The launcher's now-playing slip, reused as the mini player: cover, serif title, artist and time,
 * a round play button, and the skin's compact seek drawing along the top edge.
 */
@Composable
internal fun MiniPlayerBar(
    title: String,
    artist: String,
    artwork: Artwork?,
    isPlaying: Boolean,
    providerLabel: String?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    canSkipNext: Boolean = true,
    progress: () -> Float = { 0f },
    buffering: Boolean = false,
    modifier: Modifier = Modifier,
    durationMs: Long? = null,
    sheet: PlayerSheetState? = null,
    onPrevious: (() -> Unit)? = null,
    onCoverBounds: (Rect) -> Unit = {},
) {
    val next = playerAction(onNext)
    val previous = onPrevious?.let { playerAction(it) }
    var buttons by remember { mutableStateOf<Rect?>(null) }
    val card = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
    val gestures = if (sheet == null) card else card.miniGestures(sheet, { buttons }, previous, next.takeIf { canSkipNext })
    val palette = LocalKainosPalette.current
    val scheme = MaterialTheme.colorScheme
    if (LocalSkinTokens.current.skin == Skin.TIDELIGHT) {
        TideMini(title, artist, artwork, providerLabel, isPlaying || buffering, buffering,
            gestures, onOpen, playerAction(onToggle), next, canSkipNext, progress, onCoverBounds) { buttons = it }
        return
    }
    Slip(modifier = gestures, onClick = onOpen) {
        // Same album light as Now Playing, as a quiet wash under the cover.
        val light by rememberAlbumLight(artwork?.url)
        Column(Modifier.fillMaxWidth().albumLightStrip(light, palette.isDark)) {
            Row(
                Modifier.padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkImage(
                    artwork, title, Modifier.size(44.dp).onGloballyPositioned { onCoverBounds(it.boundsInRoot()) },
                    shape = RoundedCornerShape(LocalSkinTokens.current.rounding.normal),
                    retainWhileLoading = true,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(artist, providerLabel).filter { it.isNotBlank() }.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    Modifier.onGloballyPositioned { buttons = it.boundsInRoot() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = playerAction(onToggle),
                        shape = LocalSkinTokens.current.rounding.full,
                        color = scheme.primaryContainer,
                        contentColor = scheme.onPrimaryContainer,
                        border = BorderStroke(1.dp, palette.rule),
                        modifier = Modifier.size(if (sheet == null) 40.dp else 48.dp),
                    ) {
                        val showPause = isPlaying || buffering
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (showPause) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (showPause) "Pause" else "Play",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    IconButton(onClick = next, enabled = canSkipNext) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next")
                    }
                }
            }
            if (buffering) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 4.dp).height(CompactSeekHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                }
            } else {
                MiniPlayerProgress(progress, durationMs, isPlaying)
            }
        }
    }
}

@Composable
private fun MiniPlayerProgress(progress: () -> Float, durationMs: Long?, isPlaying: Boolean) {
    SeekTrack(
        fraction = progress(),
        durationMs = durationMs,
        isPlaying = isPlaying,
        kind = SeekKind.Compact,
        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp),
    )
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    SectionRule(title, modifier.padding(horizontal = 20.dp, vertical = 4.dp))
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun playerAction(
    action: () -> Unit,
    checked: Boolean? = null,
    haptics: HapticFeedback = LocalHapticFeedback.current,
): () -> Unit {
    val feedback = when (checked) {
        null -> HapticFeedbackType.Confirm
        false -> HapticFeedbackType.ToggleOn
        true -> HapticFeedbackType.ToggleOff
    }
    return {
        haptics.performHapticFeedback(feedback)
        action()
    }
}
