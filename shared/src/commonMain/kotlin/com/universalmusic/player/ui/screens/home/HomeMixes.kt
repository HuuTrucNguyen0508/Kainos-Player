package com.universalmusic.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.mix.MixBond
import com.universalmusic.player.domain.mix.MixIdentity
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.components.ArtworkImage
import com.universalmusic.player.ui.components.SectionRule
import com.universalmusic.player.ui.components.Slip
import com.universalmusic.player.ui.components.SourceKind
import com.universalmusic.player.ui.components.isFrost
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens

internal fun mixTitle(identity: MixIdentity): String = when (identity) {
    is MixIdentity.Circle -> "${identity.artists.first()} mix"
    is MixIdentity.Genre -> "${identity.genre.replaceFirstChar { it.uppercaseChar() }} mix"
    is MixIdentity.Favorites -> "Favorites mix"
}

/** Why these songs belong together, in the listener's terms. */
internal fun mixReason(identity: MixIdentity): String = when (identity) {
    is MixIdentity.Circle -> when (identity.bond) {
        MixBond.PLAYED_TOGETHER -> "Artists you play together"
        MixBond.LIKED_TOGETHER -> "Liked around the same time"
    }
    is MixIdentity.Genre -> "Tagged ${identity.genre} in your files"
    is MixIdentity.Favorites -> "From your hearts and liked songs"
}

/** Who else is in it: a circle names the artists beside its lead, the others their first few. */
internal fun mixArtistLine(identity: MixIdentity): String {
    val others = if (identity is MixIdentity.Circle) identity.artists.drop(1) else identity.artists
    val shown = others.take(3)
    val names = when {
        others.size > shown.size -> shown.joinToString(", ") + " and more"
        shown.size > 1 -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        else -> shown.joinToString()
    }
    return if (identity is MixIdentity.Circle) "With $names" else names
}

internal fun mixMeta(mix: SmartMix): String {
    val songs = "${mix.tracks.size} songs"
    return if (mix.freshCount == 0) songs else "$songs · ${mix.freshCount} rarely played"
}

/** How many songs in [mix] play from each source, in Library's source order. */
internal fun mixSources(mix: SmartMix): List<Pair<SourceKind, Int>> =
    mix.tracks
        .mapNotNull { it.playableSources().firstOrNull()?.provider }
        .groupingBy { it }
        .eachCount()
        .toList()
        .sortedBy { (provider, _) -> listOf(ProviderId.LOCAL, ProviderId.SPOTIFY, ProviderId.YOUTUBE_MUSIC).indexOf(provider) }
        .map { (provider, count) -> SourceKind.of(provider) to count }

/** Today's mixes as cards, two across from the second ledger column up; nothing when there are none. */
@Composable
internal fun SmartMixShelf(
    mixes: List<SmartMix>,
    columns: Int,
    note: String?,
    onPlay: (SmartMix) -> Unit,
    onSave: (SmartMix) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mixes.isEmpty()) return
    val across = if (columns >= 2) 2 else 1
    Column(modifier) {
        SectionRule("Smart mixes", Modifier.padding(bottom = 8.dp), accent = Accents.shuffle) {
            Text(
                "New each day from what you play",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            mixes.chunked(across).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    line.forEach { mix ->
                        MixCard(mix, onPlay = { onPlay(mix) }, onSave = { onSave(mix) }, modifier = Modifier.weight(1f))
                    }
                    repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        note?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun MixCard(mix: SmartMix, onPlay: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val title = mixTitle(mix.identity)
    val reason = mixReason(mix.identity)
    val artists = mixArtistLine(mix.identity)
    val meta = mixMeta(mix)
    val sources = mixSources(mix)
    val sourceWords = sources.joinToString(", ") { (kind, count) -> "$count ${kind.name}" }
    val tokens = LocalSkinTokens.current
    Slip(
        modifier.semantics { contentDescription = "Play $title. $reason. $artists. $meta, $sourceWords." },
        onClick = onPlay,
    ) {
        Column {
            Row(
                Modifier.padding(start = 14.dp, top = 14.dp, bottom = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MixCover(mix, 68.dp)
                Spacer(Modifier.size(14.dp))
                // The card's own description says all of this once.
                Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                    Text(reason, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = tokens.display),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(artists, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
                IconButton(onClick = onSave, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Save $title as a playlist")
                }
            }
            SourceBlend(sources)
        }
    }
}

/**
 * The mix's sources as one hairline split by share, so a blend of local, Spotify and YouTube reads
 * at a glance. Frost has no source hue, so it leaves the line out, as it does the ledger rails.
 */
@Composable
private fun SourceBlend(sources: List<Pair<SourceKind, Int>>) {
    if (isFrost() || sources.isEmpty()) return
    val palette = LocalKainosPalette.current
    Row(Modifier.fillMaxWidth().height(3.dp)) {
        sources.forEach { (kind, count) ->
            Box(Modifier.weight(count.toFloat()).height(3.dp).background(palette.accent(kind.slot, AccentUse.Mark)))
        }
    }
}

/** Four covers from different songs in a square; one cover, or a quiet tile, when there are fewer. */
@Composable
private fun MixCover(mix: SmartMix, size: Dp) {
    val palette = LocalKainosPalette.current
    val outer = RoundedCornerShape(LocalSkinTokens.current.rounding.normal)
    val covers = mix.tracks.mapNotNull { it.artwork }.distinctBy { it.url }.take(4)
    val gap = 2.dp
    Box(Modifier.size(size).clip(outer).background(palette.accentContainer(Accents.shuffle)), contentAlignment = Alignment.Center) {
        when {
            covers.isEmpty() -> Icon(
                Icons.Default.LibraryMusic,
                contentDescription = null,
                tint = palette.accent(Accents.shuffle, AccentUse.Mark, palette.accentContainer(Accents.shuffle)),
                modifier = Modifier.size(size / 3),
            )
            covers.size < 4 -> ArtworkImage(covers.first(), "", Modifier.size(size), seed = mix.id, shape = outer)
            else -> Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                covers.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        pair.forEach { art -> ArtworkImage(art, "", Modifier.size((size - gap) / 2), seed = art.url, shape = RoundedCornerShape(1.dp)) }
                    }
                }
            }
        }
    }
}
