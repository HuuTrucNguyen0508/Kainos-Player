package com.universalmusic.player.ui.components

import androidx.compose.ui.graphics.drawscope.Stroke
import com.universalmusic.player.ui.theme.stillwater
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import com.universalmusic.player.ui.theme.LocalNyxSpacing
import com.universalmusic.player.ui.theme.NyxLightTokens
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.ui.theme.AccentSlot
import com.universalmusic.player.ui.theme.AccentUse
import com.universalmusic.player.ui.theme.Accents
import com.universalmusic.player.ui.theme.GroundStyle
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.Skin
import com.universalmusic.player.ui.theme.TideCream
import com.universalmusic.player.ui.theme.contrastingColor
import com.universalmusic.player.ui.theme.frostGlass

/** Folio's dotted almanac paper, or Caelestia's plain background. Frost and Nyx draw their ground once at window root. */
@Composable
fun Modifier.skinGround(): Modifier {
    val palette = LocalKainosPalette.current
    val ground = LocalSkinTokens.current.ground
    if (ground == GroundStyle.WALLPAPER || ground == GroundStyle.SKY) return this
    if (LocalSkinTokens.current.skin == Skin.TIDELIGHT) {
        return tideGround(palette.scheme.primaryContainer, palette.ground, palette.isDark)
    }
    if (ground == GroundStyle.PLAIN) return background(palette.ground)
    val dot = lerp(palette.ground, palette.rule, if (palette.isDark) .8f else 1f)
    return drawWithCache {
        val spacing = 16.dp.toPx()
        val width = size.width
        val height = size.height
        val points = buildList {
            var y = spacing / 2
            while (y < height) {
                var x = spacing / 2
                while (x < width) { add(Offset(x, y)); x += spacing }
                y += spacing
            }
        }
        val radius = 1.6.dp.toPx()
        onDrawBehind {
            drawRect(palette.ground)
            drawPoints(points, PointMode.Points, dot, radius, StrokeCap.Round)
        }
    }
}

enum class SourceKind(val slot: AccentSlot, val icon: ImageVector) {
    Spotify(Accents.spotify, Icons.Default.GraphicEq),
    YouTube(Accents.youtube, Icons.Default.PlayCircle),
    Local(Accents.local, Icons.Default.SdStorage),
    Kainos(Accents.playlist, Icons.AutoMirrored.Filled.QueueMusic),
    Folder(Accents.folder, Icons.Default.Folder),
    ;

    companion object {
        fun of(provider: ProviderId): SourceKind = when (provider) {
            ProviderId.SPOTIFY -> Spotify
            ProviderId.YOUTUBE_MUSIC -> YouTube
            ProviderId.LOCAL -> Local
            ProviderId.SAMPLE -> Kainos
        }
    }
}

/**
 * Where something comes from: a short coloured mark plus its label. Folio draws a dash the way the
 * launcher marks its tiles; Caelestia a dot. The label carries the meaning, the hue only echoes it.
 */
@Composable
fun SourceMark(
    kind: SourceKind,
    label: String,
    modifier: Modifier = Modifier,
    on: Color = LocalKainosPalette.current.ground,
    showIcon: Boolean = false,
) {
    val palette = LocalKainosPalette.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showIcon) {
            val frost = LocalSkinTokens.current.skin == Skin.FROST
            Icon(kind.icon, null, Modifier.size(14.dp), tint = if (frost) MaterialTheme.colorScheme.onSurfaceVariant else palette.accent(kind.slot, AccentUse.Mark, on))
        } else {
            AccentTick(palette.accent(kind.slot, AccentUse.Mark, on))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AccentTick(color: Color) {
    // Frost has no hue to echo, so the mark would only be decoration.
    if (LocalSkinTokens.current.skin == Skin.FROST) return
    if (LocalSkinTokens.current.skin == Skin.FOLIO) {
        Box(Modifier.size(10.dp, 2.dp).background(color))
    } else {
        Box(Modifier.size(7.dp).clip(LocalSkinTokens.current.rounding.full).background(color))
    }
}

val TrackAvailability.slot: AccentSlot
    get() = when (this) {
        TrackAvailability.STREAMABLE -> Accents.availableLocal
        TrackAvailability.AVAILABLE_LOCALLY -> Accents.availableLocal
        TrackAvailability.CACHED -> Accents.cached
        TrackAvailability.DOWNLOADING -> Accents.downloading
        TrackAvailability.WAITING_FOR_NETWORK -> Accents.waiting
        TrackAvailability.UNAVAILABLE -> Accents.unavailable
        TrackAvailability.FAILED -> Accents.failed
    }

private val TrackAvailability.icon: ImageVector
    get() = when (this) {
        TrackAvailability.STREAMABLE -> Icons.Default.PlayArrow
        TrackAvailability.AVAILABLE_LOCALLY -> Icons.Default.SdStorage
        TrackAvailability.CACHED -> Icons.Default.OfflinePin
        TrackAvailability.DOWNLOADING -> Icons.Default.Downloading
        TrackAvailability.WAITING_FOR_NETWORK -> Icons.Default.HourglassEmpty
        TrackAvailability.UNAVAILABLE -> Icons.Default.CloudOff
        TrackAvailability.FAILED -> Icons.Default.ErrorOutline
    }

/** Offline state: icon and label always, hue as reinforcement only. */
@Composable
fun AvailabilityMark(
    status: TrackAvailability,
    label: String,
    modifier: Modifier = Modifier,
    on: Color = LocalKainosPalette.current.ground,
) {
    if (status == TrackAvailability.STREAMABLE) return
    val palette = LocalKainosPalette.current
    val mark = palette.accent(status.slot, AccentUse.Mark, on)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(status.icon, null, Modifier.size(14.dp), tint = mark)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (status == TrackAvailability.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The launcher's icon tile: art inside a rounded tile with a short coloured underline, the title
 * and a source line beneath. Caelestia shows the same parts as a tonal card with larger art.
 */
@Composable
fun IconTile(
    title: String,
    subtitle: String?,
    accent: AccentSlot,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = if (LocalSkinTokens.current.skin == Skin.FOLIO) 104.dp else 136.dp,
    art: @Composable (Modifier) -> Unit,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val folio = tokens.skin == Skin.FOLIO
    val tileColor = if (folio) palette.tile else MaterialTheme.colorScheme.surfaceContainer
    val frost = tokens.skin == Skin.FROST
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(if (folio || frost) tokens.rounding.large else tokens.rounding.extraLarge)
    Column(
        modifier.width(width).clip(shape).clickable(onClick = onClick).then(
            // Frost's tiles sit straight on the glass, as the shell's launcher tiles do.
            if (folio || frost) Modifier else Modifier.background(tileColor),
        ),
        horizontalAlignment = if (folio) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        if (folio) {
            Column(
                Modifier.fillMaxWidth().clip(shape).background(tileColor).border(1.dp, palette.hair, shape).padding(top = 12.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                art(Modifier.size(width * .56f))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.size(16.dp, 2.dp).background(palette.accent(accent, AccentUse.Mark, tileColor)))
            }
            Spacer(Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Column(Modifier.padding(8.dp)) {
                art(Modifier.fillMaxWidth().height(width - 16.dp))
                Spacer(Modifier.height(8.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (!frost) Box(Modifier.size(6.dp).clip(tokens.rounding.full).background(palette.accent(accent, AccentUse.Mark, tileColor)))
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The launcher's now-playing slip: one raised card. Folio is a sheet with a hairline; Caelestia a tonal container. */
@Composable
fun Slip(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val folio = tokens.skin == Skin.FOLIO
    val stillwater = tokens.skin.stillwater
    val shape = RoundedCornerShape(if (folio || stillwater != null) tokens.rounding.large else tokens.rounding.extraLarge)
    val color = stillwater?.card ?: if (folio) palette.sheet else MaterialTheme.colorScheme.surfaceContainer
    val border = if (folio || stillwater != null) BorderStroke(1.dp, palette.hair) else null
    if (tokens.skin == Skin.FROST) {
        // Inside a sheet a Frost card is a lift, lighter than the glass under it; on its own (the
        // mini bar) it is a dense glass bar over the wallpaper's dark rock.
        val card = androidx.compose.foundation.shape.RoundedCornerShape(tokens.rounding.large)
        val clickable = if (onClick != null) Modifier.clip(card).clickable(onClick = onClick) else Modifier
        if (insideFrostSheet()) {
            FrostLift(modifier.then(clickable), card) { content() }
        } else {
            FrostSheet(modifier.then(clickable), GlassDensity.Dense, card) { content() }
        }
        return
    }
    if (tokens.skin == Skin.NYX) {
        val card = RoundedCornerShape(tokens.rounding.normal)
        val clickable = if (onClick != null) Modifier.clip(card).clickable(onClick = onClick) else Modifier
        Box(
            modifier
                .clip(card)
                .then(clickable)
                .drawBehind {
                    drawRect(NyxLightTokens.slabOver)
                    drawLine(NyxLightTokens.topLight, Offset(0f, 0.5f), Offset(size.width, 0.5f), 1f)
                }
                .border(1.dp, NyxLightTokens.hair, card),
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                content()
            }
        }
        return
    }
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, border = border, shadowElevation = if (tokens.skin == Skin.TIDELIGHT) 3.dp else if (folio) 1.dp else 0.dp, content = content)
    } else {
        Surface(modifier = modifier, shape = shape, color = color, border = border, shadowElevation = if (tokens.skin == Skin.TIDELIGHT) 3.dp else if (folio) 1.dp else 0.dp, content = content)
    }
}

/**
 * A section heading. Folio sets it in italic serif over a hairline rule, like the launcher's
 * almanac; Caelestia uses the shell's medium title.
 */
@Composable
fun SectionRule(
    title: String,
    modifier: Modifier = Modifier,
    accent: AccentSlot? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val folio = tokens.skin == Skin.FOLIO
    Row(
        modifier.fillMaxWidth().then(
            if (folio) Modifier.drawBehind {
                drawLine(palette.rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            } else Modifier,
        ).padding(vertical = if (folio) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        accent?.takeUnless { tokens.skin == Skin.TIDELIGHT }?.let {
            AccentTick(palette.accent(it, AccentUse.Mark))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            title,
            style = if (tokens.skin == Skin.TIDELIGHT) MaterialTheme.typography.titleLarge
                else if (folio) MaterialTheme.typography.titleMedium.copy(fontStyle = FontStyle.Italic) else MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke(this)
    }
}

/** One row of a hairline ledger. Folio rules each row; Caelestia leaves rows open on the surface. */
@Composable
fun LedgerRow(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    highlighted: Boolean = false,
    header: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val folio = tokens.skin == Skin.FOLIO
    val nyx = tokens.skin == Skin.NYX
    val stillwater = tokens.skin.stillwater
    val shape = RoundedCornerShape(if (folio) 0.dp else tokens.rounding.normal)
    val fill = when {
        nyx -> Color.Transparent
        highlighted -> if (folio) palette.sheet else MaterialTheme.colorScheme.secondaryContainer
        header && !folio -> MaterialTheme.colorScheme.surfaceContainer
        else -> Color.Transparent
    }
    val line = if (header) palette.rule else palette.hair
    Row(
        modifier
            .fillMaxWidth()
            .then(
                when {
                    nyx && highlighted -> Modifier.nyxWash(shape, full = false)
                    stillwater != null && highlighted -> Modifier.stillwaterSelection()
                    else -> Modifier.clip(shape).background(fill)
                },
            )
            .then(
                when {
                    onClick != null && onLongClick != null -> Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick)
                    onClick != null -> Modifier.clickable(onClick = onClick)
                    else -> Modifier
                },
            )
            .then(
                when {
                    folio -> Modifier.drawBehind {
                        drawLine(line, Offset(0f, size.height - .5f), Offset(size.width, size.height - .5f), 1.dp.toPx())
                        if (highlighted) drawLine(palette.scheme.primary, Offset(1f, 0f), Offset(1f, size.height), 2.dp.toPx())
                    }
                    nyx && header -> Modifier.drawBehind {
                        drawLine(NyxLightTokens.hair, Offset(0f, size.height - .5f), Offset(size.width, size.height - .5f), 1f)
                    }
                    else -> Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = if (header) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tokens.skin == Skin.TIDELIGHT) 8.dp else 12.dp),
        content = content,
    )
}

/** Ledger header cell text: italic serif in Folio, label style in Caelestia. */
@Composable
fun LedgerHeaderText(text: String, modifier: Modifier = Modifier) {
    val folio = LocalSkinTokens.current.skin == Skin.FOLIO
    Text(
        text,
        modifier = modifier,
        style = if (folio) MaterialTheme.typography.labelMedium.copy(fontFamily = LocalSkinTokens.current.display, fontStyle = FontStyle.Italic)
        else MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/**
 * A filter chip that answers "is this on?" plainly: Folio fills it with ink and a check, like the
 * launcher's week strip; Caelestia uses the shell's secondary container. [accent] tints the
 * unselected leading mark so each filter keeps its hue.
 */
@Composable
fun KainosChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    accent: AccentSlot? = null,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val folio = tokens.skin == Skin.FOLIO
    val scheme = MaterialTheme.colorScheme
    val frost = tokens.skin == Skin.FROST
    if (tokens.skin == Skin.NYX) {
        val spacing = LocalNyxSpacing.current
        val chipShape = RoundedCornerShape(tokens.rounding.extraSmall)
        val contentAlpha = if (enabled) 1f else 0.45f
        val textColor = (if (selected) scheme.onSurface else scheme.onSurfaceVariant).copy(alpha = contentAlpha)
        Box(
            modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = spacing.cell * 7)
                .then(
                    if (selected) Modifier.nyxWash(chipShape, full = true)
                    else Modifier
                        .clip(chipShape)
                        .background(NyxLightTokens.buttonSubtle)
                        .border(1.dp, NyxLightTokens.hair, chipShape),
                )
                .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
                .padding(horizontal = spacing.md, vertical = spacing.xs),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                when {
                    selected -> Icon(
                        Icons.Default.Check,
                        null,
                        Modifier.size(16.dp),
                        tint = NyxLightTokens.highlight.copy(alpha = contentAlpha),
                    )
                    leadingIcon != null -> Icon(
                        leadingIcon,
                        null,
                        Modifier.size(16.dp),
                        tint = (accent?.let { palette.accent(it, AccentUse.Mark) } ?: scheme.onSurfaceVariant).copy(alpha = contentAlpha),
                    )
                    accent != null -> Box(
                        Modifier
                            .size(spacing.xs)
                            .background(palette.accent(accent, AccentUse.Mark).copy(alpha = contentAlpha)),
                    )
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    color = textColor,
                    maxLines = 1,
                )
            }
        }
        return
    }
    if (tokens.skin == Skin.TIDELIGHT) {
        Row(modifier.clip(tokens.rounding.full)
            .toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            val ink = if (selected) scheme.onPrimary else scheme.onSurface
            Row(Modifier.background(if (selected) scheme.primary else scheme.surfaceVariant, tokens.rounding.full)
                .padding(horizontal = 7.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                val icon = if (selected) Icons.Default.Check else leadingIcon
                if (icon != null) Icon(icon, null, Modifier.size(15.dp), tint = ink)
                Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    color = if (enabled) ink else ink.copy(alpha = .45f))
            }
        }
        return
    }
    // Folio and Frost mark "on" by inverting ink and ground.
    val selectedFill = if (folio) scheme.onBackground else if (frost) scheme.primary else scheme.secondaryContainer
    val selectedInk = if (folio) scheme.background else if (frost) scheme.onPrimary else scheme.onSecondaryContainer
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        label = { Text(label, maxLines = 1) },
        shape = if (folio) tokens.rounding.full else MaterialTheme.shapes.small,
        leadingIcon = {
            when {
                selected -> Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                leadingIcon != null -> Icon(leadingIcon, null, Modifier.size(16.dp), tint = accent?.let { palette.accent(it, AccentUse.Mark) } ?: scheme.onSurfaceVariant)
                accent != null && !frost -> Box(Modifier.size(8.dp).clip(tokens.rounding.full).background(palette.accent(accent, AccentUse.Mark)))
            }
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = tokens.skin.stillwater?.pill ?: Color.Transparent,
            selectedContainerColor = selectedFill,
            selectedLabelColor = selectedInk,
            selectedLeadingIconColor = selectedInk,
            labelColor = scheme.onSurface,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = if (folio) palette.rule else if (frost) palette.hair else tokens.skin.stillwater?.pillRing ?: scheme.outline,
            selectedBorderColor = tokens.skin.stillwater?.chipRing ?: Color.Transparent,
        ),
    )
}

/**
 * Placeholder art when a track has no cover: the key's accent hue as a soft diagonal, with its
 * initial set in the display face.
 */
@Composable
fun PlaceholderArt(seed: String, modifier: Modifier = Modifier) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val frost = tokens.skin == Skin.FROST
    val nyx = tokens.skin == Skin.NYX
    val stillwater = tokens.skin.stillwater
    val initial = seed.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"
    if (tokens.skin == Skin.TIDELIGHT) {
        val hue = lerp(TideStatus, palette.accents.forKey(seed), .42f)
        BoxWithConstraints(modifier.background(Brush.linearGradient(listOf(hue, TideStatus))).drawBehind {
            val center = Offset(size.width * .70f, size.height * .76f)
            for (i in 3..14) drawCircle(TideCream.copy(alpha = .09f), size.minDimension * i / 15,
                center, style = Stroke(size.minDimension / 110f))
        }, contentAlignment = Alignment.Center) {
            // A compressed or fully clipped shelf can give the tile zero height.
            if (constraints.maxWidth == 0 || constraints.maxHeight == 0) return@BoxWithConstraints
            val edge = minOf(maxWidth, maxHeight, 320.dp)
            val size = with(LocalDensity.current) { (edge * .52f).toSp() }
            Text(initial, style = MaterialTheme.typography.displaySmall.copy(fontSize = size, lineHeight = size),
                color = TideCream)
        }
        return
    }
    if (stillwater != null) {
        val hue = palette.accents.forKey(seed)
        // Missing covers keep their monogram in the list. At album size it becomes the record label.
        BoxWithConstraints(
            modifier.background(lerp(stillwater.surface, hue, .14f)).drawBehind {
                if (size.minDimension >= stillwater.coverDetailMin.toPx()) {
                    val radius = size.minDimension * .44f
                    drawCircle(stillwater.ink, radius)
                    for (ring in 5..10) {
                        drawCircle(hue.copy(alpha = .18f), radius * ring / 11, style = Stroke(radius / 120))
                    }
                    drawCircle(hue, radius * .36f)
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            val edge = minOf(maxWidth, maxHeight)
            val label = edge >= stillwater.coverDetailMin
            val size = with(LocalDensity.current) { (edge * if (label) .18f else .44f).toSp() }
            Text(initial, style = MaterialTheme.typography.displaySmall.copy(fontSize = size, lineHeight = size), color = if (label) stillwater.ink else hue)
        }
        return
    }
    // Frost draws the shell's neutral cover plate for missing art, never a hue.
    val plate = frostGlass(palette.isDark)
    val hue = if (frost) plate.coverPlateTop else palette.accents.forKey(seed)
    val deep = if (frost) plate.coverPlateBottom else lerp(hue, palette.scheme.onBackground.takeIf { !palette.isDark } ?: Color.Black, if (nyx) .65f else .35f)
    val ink = if (frost) contrastingColor(Color.White, lerp(hue, deep, .5f), Color.White, 3.0)
        else if (nyx) MaterialTheme.colorScheme.onSurface
        else contrastingColor(palette.ground, deep, palette.ground, 3.0)
    BoxWithConstraints(
        modifier
            .background(if (frost) Brush.verticalGradient(listOf(hue, deep)) else Brush.linearGradient(listOf(hue, deep)))
            .then(if (nyx) Modifier.nyxScreenDoorOverlay() else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (frost) {
            // The initial's capital stands about 30% of the plate (Fira's cap height is ~0.69 em), so a
            // Now Playing plate and a list thumbnail keep one proportion. Large figures take the
            // shell's ExtraLight cut; a thumbnail-sized letter keeps the regular cut so it stays legible.
            val size = with(LocalDensity.current) { (minOf(maxWidth, maxHeight) * .44f).toSp() }
            Text(
                initial,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = size,
                    lineHeight = size,
                    fontWeight = if (size.value >= 32f) FontWeight.ExtraLight else FontWeight.Normal,
                ),
                color = ink,
            )
        } else {
            Text(
                initial,
                style = MaterialTheme.typography.headlineSmall.copy(fontFamily = tokens.display),
                color = ink,
            )
        }
    }
}

/** Small accent-filled badge (quality, counts). Text resolves against its own container. */
@Composable
fun AccentBadge(text: String, slot: AccentSlot, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    // Tidelight has no purple or grey of its own; quality keeps its coded hues.
    val tide = tokens.skin == Skin.TIDELIGHT && (slot == AccentSlot.Purple || slot == AccentSlot.Gray)
    val container = if (tide) palette.scheme.surfaceVariant else palette.accentContainer(slot)
    Row(
        modifier.widthIn(min = 0.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(tokens.rounding.small))
            .background(container)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Frost has no hue for the slot to echo, so the label takes the muted ink rather than a third grey.
        val ink = if (tide || tokens.skin == Skin.FROST) MaterialTheme.colorScheme.onSurfaceVariant
            else palette.accent(slot, AccentUse.Text, container)
        icon?.let { Icon(it, null, Modifier.size(14.dp), tint = ink) }
        Text(text, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1)
    }
}


/** The main play control: Folio's ink circle, Caelestia's wide filled primary button. */
@Composable
fun PlayButton(
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 72.dp,
) {
    val tokens = LocalSkinTokens.current
    val scheme = MaterialTheme.colorScheme
    val folio = tokens.skin == Skin.FOLIO
    if (tokens.skin == Skin.NYX) {
        val spacing = LocalNyxSpacing.current
        val shape = RoundedCornerShape(tokens.rounding.normal)
        val width = maxOf(spacing.cell * 12, 60.dp)
        val height = maxOf(spacing.cell * 10, 50.dp)
        val alpha = if (enabled) 1f else 0.38f
        Box(
            modifier
                .size(width, height)
                .nyxGlowButton(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playing) "Pause" else "Play",
                tint = scheme.onSurface.copy(alpha = alpha),
                modifier = Modifier.size(30.dp),
            )
        }
        return
    }
    val round = folio || tokens.skin == Skin.STILLWATER || tokens.skin == Skin.TIDELIGHT
    val press = if (tokens.skin == Skin.TIDELIGHT) remember { MutableInteractionSource() } else null
    Surface(
        onClick = onClick,
        interactionSource = press,
        enabled = enabled,
        shadowElevation = if (tokens.skin == Skin.TIDELIGHT) 8.dp else 0.dp,
        shape = when {
            folio -> tokens.rounding.full
            round -> androidx.compose.foundation.shape.CircleShape
            else -> RoundedCornerShape(tokens.rounding.large)
        },
        color = if (folio) scheme.onBackground else scheme.primary,
        contentColor = if (folio) scheme.background else scheme.onPrimary,
        modifier = (if (press != null) modifier.tidePress(press, .92f) else modifier).size(if (round) size else size * 1.25f, if (round) size else size * .8f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playing) "Pause" else "Play",
                modifier = Modifier.size(size / 2),
            )
        }
    }
}

/**
 * An icon toggle whose on state is a filled container in its accent hue, so "on" never rests on
 * tint alone. Caelestia squares the container when on, the shell's checked-button morph.
 */
@Composable
fun AccentToggle(
    checked: Boolean,
    onClick: () -> Unit,
    slot: AccentSlot,
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val frost = tokens.skin == Skin.FROST
    if (tokens.skin == Skin.TIDELIGHT) {
        val scheme = MaterialTheme.colorScheme
        val heart = slot == Accents.heart
        val color = when {
            !checked -> scheme.onSurface
            heart -> palette.accents.pink
            else -> scheme.onPrimary
        }
        androidx.compose.material3.IconButton(
            onClick, modifier.size(48.dp).background(if (checked && !heart) scheme.primary else Color.Transparent, tokens.rounding.full),
            enabled = enabled,
        ) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription, tint = if (enabled) color else color.copy(alpha = .38f))
                if (checked && !heart) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)
                    .size(4.dp).background(color, tokens.rounding.full))
            }
        }
        return
    }
    if (tokens.skin == Skin.NYX) {
        val spacing = LocalNyxSpacing.current
        val boxShape = RoundedCornerShape(tokens.rounding.extraSmall)
        val alpha = if (enabled) 1f else 0.38f
        androidx.compose.material3.IconToggleButton(
            checked = checked,
            onCheckedChange = { onClick() },
            enabled = enabled,
            shape = boxShape,
            modifier = modifier,
            colors = androidx.compose.material3.IconButtonDefaults.iconToggleButtonColors(
                containerColor = Color.Transparent,
                checkedContainerColor = Color.Transparent,
                checkedContentColor = NyxLightTokens.highlight.copy(alpha = alpha),
                contentColor = NyxLightTokens.soft.copy(alpha = alpha),
            ),
        ) {
            Box(
                Modifier
                    .size(maxOf(spacing.cell * 7, 35.dp))
                    .then(if (checked) Modifier.nyxWash(boxShape, full = true) else Modifier.clip(boxShape)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = contentDescription)
            }
        }
        return
    }
    // Frost has no hue: "on" inverts ink and ground, as the shell marks its active workspace.
    val container = if (frost) MaterialTheme.colorScheme.primary else palette.accentContainer(slot)
    val shape = if (checked && tokens.skin == Skin.CAELESTIA) {
        androidx.compose.foundation.shape.RoundedCornerShape(tokens.rounding.normal)
    } else {
        tokens.rounding.full
    }
    androidx.compose.material3.IconToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        enabled = enabled,
        shape = shape,
        modifier = modifier,
        colors = androidx.compose.material3.IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = container,
            checkedContentColor = if (frost) MaterialTheme.colorScheme.onPrimary else palette.accent(slot, AccentUse.Mark, container),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/**
 * A screen's title, set large in the display face. [ghost] (a count or a time) sits behind it as an
 * outlined numeral, the launcher almanac's ghost; [eyebrow] is a short italic line above.
 */
@Composable
fun DisplayHero(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    ghost: String? = null,
    accent: AccentSlot? = null,
) {
    val palette = LocalKainosPalette.current
    val tokens = LocalSkinTokens.current
    val typography = MaterialTheme.typography
    val plainTitle = tokens.skin == Skin.TIDELIGHT || tokens.skin == Skin.FROST || tokens.skin.stillwater != null
    if (tokens.skin == Skin.NYX) {
        val spacing = LocalNyxSpacing.current
        val pillShape = RoundedCornerShape(tokens.rounding.normal)
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            NyxCutTitle(
                text = title,
                style = typography.displayLarge,
            )
            eyebrow?.let {
                Box(
                    Modifier
                        .clip(pillShape)
                        .background(NyxLightTokens.slabOver)
                        .border(1.dp, NyxLightTokens.hair, pillShape)
                        .padding(horizontal = spacing.md, vertical = spacing.xs),
                ) {
                    Text(
                        it,
                        style = typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        return
    }
    Column(modifier.fillMaxWidth()) {
        eyebrow?.let {
            Text(
                it,
                // Frost sets the line in the plain sans, like the shell's captions.
                style = if (plainTitle) typography.labelLarge else typography.titleSmall.copy(fontFamily = tokens.display, fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(contentAlignment = Alignment.CenterStart) {
            // Frost keeps the headline alone: the ghost numeral would only compete with it.
            ghost?.takeUnless { plainTitle }?.let {
                Text(
                    it,
                    style = typography.displayLarge.copy(
                        fontFamily = tokens.display,
                        fontSize = typography.displayLarge.fontSize * 1.5f,
                        drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f),
                    ),
                    color = (accent?.let { slot -> palette.accent(slot) } ?: palette.rule).copy(alpha = .22f),
                    modifier = Modifier.clearAndSetSemantics { },
                    maxLines = 1,
                )
            }
            Text(
                title,
                style = typography.displayMedium.copy(fontFamily = tokens.display),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = if (ghost != null && !plainTitle) 12.dp else 0.dp),
            )
        }
    }
}
