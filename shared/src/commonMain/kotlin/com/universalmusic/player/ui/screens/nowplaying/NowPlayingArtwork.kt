package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import com.universalmusic.player.ui.theme.stillwater
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.size.Precision
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.ui.LocalPlayerSheet
import com.universalmusic.player.ui.components.AlbumLightCover
import com.universalmusic.player.ui.components.ArtworkImage
import com.universalmusic.player.ui.theme.LocalSkinTokens


@Composable
internal fun ColumnScope.NowPlayingArtwork(
    title: String?,
    artwork: Artwork?,
    artMax: Dp,
    expand: Boolean,
    compact: Boolean,
    light: Color,
    onPositioned: (Rect) -> Unit,
) {
    if (expand) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(min = 120.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            val widthShare = if (compact) maxWidth else maxWidth * 0.92f
            NowPlayingArtworkFrame(
                title = title,
                artwork = artwork,
                light = light,
                modifier = Modifier
                    .size(minOf(widthShare, maxHeight, artMax))
                    .onGloballyPositioned { onPositioned(it.boundsInRoot()) },
            )
        }
    } else {
        NowPlayingArtworkFrame(
            title = title,
            artwork = artwork,
            light = light,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = artMax)
                .fillMaxWidth()
                .aspectRatio(1f)
                .onGloballyPositioned { onPositioned(it.boundsInRoot()) },
        )
    }
}

@Composable
internal fun NowPlayingArtworkFrame(
    title: String?,
    artwork: Artwork?,
    light: Color,
    modifier: Modifier,
) {
    val sheet = LocalPlayerSheet.current
    if (sheet == null) {
        AlbumCover(title, artwork, light, modifier)
    } else {
        Box(modifier.onGloballyPositioned(sheet::measureCover)) {
            AlbumCover(title, artwork, light, with(sheet) { Modifier.fillMaxSize().liftCover() })
        }
    }
}

@Composable
private fun AlbumCover(title: String?, artwork: Artwork?, light: Color, modifier: Modifier) {
    val tokens = LocalSkinTokens.current
    val stillwater = tokens.skin.stillwater
    val corner = RoundedCornerShape(if (stillwater != null) tokens.rounding.normal else tokens.rounding.large)
    AlbumLightCover(light, modifier) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = corner,
            tonalElevation = 0.dp,
            shadowElevation = if (stillwater != null) 0.dp else 3.dp,
            border = stillwater?.let { BorderStroke(1.dp, it.skyRing) },
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            if (title == null) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxSize(0.3f),
                    )
                }
            } else {
                ArtworkImage(
                    artwork = artwork,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    seed = title,
                    shape = corner,
                    // INEXACT may reuse an unsampled thumbnail regardless of these larger bounds.
                    precision = Precision.EXACT,
                    retainWhileLoading = true,
                )
            }
        }
    }
}
