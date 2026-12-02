package com.universalmusic.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Check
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
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.mix.MixBond
import com.universalmusic.player.domain.mix.MixIdentity
import com.universalmusic.player.domain.mix.SmartMix
import com.universalmusic.player.domain.model.Artwork
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.components.ArtworkImage
import com.universalmusic.player.ui.components.PlaceholderArt
import com.universalmusic.player.ui.components.SectionRule
import com.universalmusic.player.ui.components.Slip
import com.universalmusic.player.ui.components.SourceKind
import com.universalmusic.player.ui.components.SourceMark
import com.universalmusic.player.ui.components.isFrost
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.NyxLightTokens
import com.universalmusic.player.ui.theme.Skin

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

/** One square of a mix's cover: a song's art, or a placeholder lettered from [seed] when it has none. */
internal data class MixTile(val artwork: Artwork?, val seed: String)

/**
 * Four squares for [mix]'s cover, in mix order: one per artist first, so the cover reads as the
 * blend it is, then other songs. A cover already shown is not shown twice.
 */
internal fun mixCoverTiles(mix: SmartMix): List<MixTile> {
    val tiles = ArrayList<MixTile>(4)
    val usedTracks = HashSet<String>()
    val usedArt = HashSet<String>()
    val usedArtists = HashSet<String>()
    fun take(oneArtistEach: Boolean) {
        for (track in mix.tracks) {
            if (tiles.size == 4) return
            val artist = track.artists.firstOrNull()?.name ?: continue
            val art = track.artwork
            if (track.canonicalId in usedTracks || (art != null && art.url in usedArt)) continue
            if (oneArtistEach && !usedArtists.add(DuplicateTracks.artistKey(artist) ?: artist)) continue
            usedTracks += track.canonicalId
            art?.let { usedArt += it.url }
            tiles += MixTile(art, if (oneArtistEach) artist else track.title)
        }
    }
    take(oneArtistEach = true)
    take(oneArtistEach = false)
    return tiles
}

/**
 * How many mix cards each row holds: one per row on phones, three in one row where three fit, else
 * two across. An odd count gives the lead mix a row of its own, so no row ends in an empty slot.
 */
internal fun smartMixRows(mixCount: Int, shelfColumns: Int): List<Int> = when {
    shelfColumns <= 1 || mixCount <= 1 -> List(mixCount) { 1 }
    mixCount == 3 && shelfColumns >= 3 -> listOf(3)
    else -> List(mixCount % 2) { 1 } + List(mixCount / 2) { 2 }
}

/** Today's mixes as cards, in rows from [smartMixRows]; nothing when there are none. */
@Composable
internal fun SmartMixShelf(
    mixes: List<SmartMix>,
    columns: Int,
    savedIds: Set<String>,
    note: String?,
    onPlay: (SmartMix) -> Unit,
    onSave: (SmartMix) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mixes.isEmpty()) return
    Column(modifier) {
        SectionRule("Smart mixes", Modifier.padding(bottom = 8.dp), accent = Accents.shuffle) {
            Text(
                "New each day from what you play",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var start = 0
            smartMixRows(mixes.size, columns).forEach { size ->
                val line = mixes.subList(start, start + size)
                start += size
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    line.forEach { mix ->
                        MixCard(mix, saved = mix.id in savedIds, onPlay = { onPlay(mix) }, onSave = { onSave(mix) }, modifier = Modifier.weight(1f))
                    }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MixCard(mix: SmartMix, saved: Boolean, onPlay: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val title = mixTitle(mix.identity)
    val reason = mixReason(mix.identity)
    val artists = mixArtistLine(mix.identity)
    val meta = mixMeta(mix)
    val sources = mixSources(mix)
    val sourceWords = sources.joinToString(", ") { (kind, count) -> "$count ${kind.name}" }
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val surface = when (tokens.skin) {
        Skin.FOLIO -> palette.sheet
        Skin.NYX -> NyxLightTokens.slabOver
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    Slip(
        modifier.semantics { contentDescription = "Play $title. $reason. $artists. $meta, $sourceWords." },
        onClick = onPlay,
    ) {
        Row(
            Modifier.padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MixCover(mix, 76.dp)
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
                FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    sources.forEach { (kind, count) -> SourceMark(kind, "$count ${sourceWord(kind)}", on = surface) }
                }
            }
            IconButton(onClick = onSave, enabled = !saved, modifier = Modifier.size(48.dp)) {
                Icon(
                    if (saved) Icons.Default.Check else Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = if (saved) "Saved $title as a playlist" else "Save $title as a playlist",
                    tint = when {
                        !saved -> MaterialTheme.colorScheme.onSurfaceVariant
                        isFrost() -> MaterialTheme.colorScheme.onSurface
                        else -> palette.accent(Accents.playlist, AccentUse.Mark, surface)
                    },
                )
            }
        }
    }
}

private fun sourceWord(kind: SourceKind): String = when (kind) {
    SourceKind.Local -> "local"
    else -> kind.name
}

/** A two-by-two of [mixCoverTiles]: covers where songs have them, lettered placeholders where not. */
@Composable
private fun MixCover(mix: SmartMix, size: Dp) {
    val rounding = LocalSkinTokens.current.rounding
    val tiles = mixCoverTiles(mix)
    val gap = 2.dp
    // Decoration: the card's description names the mix, so placeholder letters stay out of it.
    Box(Modifier.size(size).clip(RoundedCornerShape(rounding.normal)).clearAndSetSemantics {}) {
        if (tiles.size < 4) {
            tiles.firstOrNull()?.let { ArtworkImage(it.artwork, "", Modifier.fillMaxSize(), seed = it.seed, shape = RoundedCornerShape(0.dp)) }
                ?: PlaceholderArt(mix.id, Modifier.fillMaxSize())
            return@Box
        }
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            tiles.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pair.forEach { tile ->
                        ArtworkImage(tile.artwork, "", Modifier.size((size - gap) / 2), seed = tile.seed, shape = RoundedCornerShape(rounding.extraSmall))
                    }
                }
            }
        }
    }
}
