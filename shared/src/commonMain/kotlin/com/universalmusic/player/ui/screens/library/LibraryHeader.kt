package com.universalmusic.player.ui.screens

import androidx.compose.foundation.shape.RoundedCornerShape
import com.universalmusic.player.ui.components.TideFieldShape
import com.universalmusic.player.ui.components.tideField
import com.universalmusic.player.ui.components.tideFieldColors

import com.universalmusic.player.ui.theme.stillwater
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.universalmusic.player.ui.theme.isTidelight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.platform.platformLabel
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.ui.components.NyxCutTitle
import com.universalmusic.player.ui.components.isNyx
import com.universalmusic.player.ui.reportsTextInputFocus
import com.universalmusic.player.ui.theme.LocalNyxSpacing
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.NyxLightTokens
import kotlin.math.roundToInt

/** The part of Library's chrome that folds away on the way down the list and comes back at its top. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryCollapsingHeader(
    scrollBehavior: TopAppBarScrollBehavior,
    chromeHeightPx: Int,
    onChromeHeightPx: (Int) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clipToBounds()
            .layout { measurable, constraints ->
                // Keep the header measured at full height. Only its visible window follows the drag.
                val full = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                val offset = if (chromeHeightPx == 0) 0 else scrollBehavior.state.heightOffset.roundToInt()
                layout(full.width, constraints.constrainHeight(full.height + offset)) {
                    full.placeRelativeWithLayer(0, offset)
                }
            }
            .onSizeChanged { size ->
                if (size.height > 0 && size.height != chromeHeightPx) {
                    onChromeHeightPx(size.height)
                    scrollBehavior.state.heightOffsetLimit = -size.height.toFloat()
                }
            },
        content = content,
    )
}

/** Nyx's open-sky Library header band: grid-cut title over the unblurred nebula and a dark stats island. */
@Composable
internal fun NyxLibrarySkyHeader(
    compact: Boolean,
    localCount: Int,
    favoritesCount: Int,
    albumCount: Int,
    folderCount: Int,
    localState: ProviderState,
    onRefreshLocal: () -> Unit,
) {
    val spacing = LocalNyxSpacing.current
    val tokens = LocalSkinTokens.current
    val islandShape = RoundedCornerShape(tokens.rounding.normal)
    val bandHeight = if (compact) spacing.cell * 20 else spacing.cell * 30
    val statsMinHeight = if (platformLabel() == "Android") 48.dp else 35.dp
    Box(
        Modifier
            .fillMaxWidth()
            .height(bandHeight)
            .drawBehind {
                drawLine(NyxLightTokens.hair, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f)
            },
    ) {
        NyxCutTitle(
            text = "Library",
            style = if (compact) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = if (compact) spacing.lg else spacing.xxl, bottom = spacing.lg),
        )
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = spacing.lg, bottom = spacing.lg)
                .height(maxOf(spacing.cell * 7, statsMinHeight))
                .clip(islandShape)
                .background(NyxLightTokens.slabOver)
                .border(1.dp, NyxLightTokens.hair, islandShape)
                .padding(start = spacing.md, end = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!compact) {
                NyxStatPair(localCount.toString(), if (localCount == 1) "local song" else "local songs")
                NyxStatPair(favoritesCount.toString(), "hearted")
                NyxStatPair(albumCount.toString(), if (albumCount == 1) "album" else "albums")
                if (folderCount > 0) {
                    NyxStatPair(folderCount.toString(), if (folderCount == 1) "folder" else "folders")
                }
            } else {
                NyxStatPair(localCount.toString(), "songs")
            }
            LibraryRefreshButton(localState, onRefreshLocal)
        }
    }
}

@Composable
private fun NyxStatPair(value: String, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** The narrow title line: "Library" and the rescan button. */
@Composable
internal fun LibraryTitleRow(localState: ProviderState, onRefreshLocal: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(if (isTidelight()) 66.dp else 48.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Library", style = if (isTidelight()) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium)
        LibraryRefreshButton(localState, onRefreshLocal)
    }
}

/** The wide title line: title, a capped search field and the filters, with rescan at the far end. */
@Composable
internal fun LibraryCompactLine(
    localState: ProviderState,
    onRefreshLocal: () -> Unit,
    searchField: @Composable (Modifier) -> Unit,
    filters: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Library", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
        searchField(Modifier.width(LibraryCompactSearchWidth))
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { filters() }
        LibraryRefreshButton(localState, onRefreshLocal)
    }
}

internal val LibraryCompactSearchWidth = 520.dp

@Composable
private fun LibraryRefreshButton(localState: ProviderState, onRefreshLocal: () -> Unit) {
    IconButton(
        onClick = onRefreshLocal,
        enabled = localState != ProviderState.LOADING,
    ) {
        if (localState == ProviderState.LOADING) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                Icons.Default.Refresh,
                contentDescription = "Rescan music folders",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Library's search field. Enter plays the top match when Songs is on screen; Escape clears and
 * lets go of focus, so typing elsewhere starts a fresh type-to-search.
 */
@Composable
internal fun LibrarySearchField(
    queryField: TextFieldValue,
    onQueryField: (TextFieldValue) -> Unit,
    searchFocusRequester: FocusRequester,
    onSearchFocusChanged: (Boolean) -> Unit,
    songsShown: Boolean,
    songs: List<Track>,
    queueSongs: List<Track>,
    onPlayTracks: (List<Track>, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val nyx = isNyx()
    val stillwater = LocalSkinTokens.current.skin.stillwater
    OutlinedTextField(
        value = queryField,
        onValueChange = onQueryField,
        shape = if (isTidelight()) TideFieldShape else if (nyx || stillwater != null) MaterialTheme.shapes.medium else OutlinedTextFieldDefaults.shape,
        colors = if (isTidelight()) tideFieldColors() else if (nyx) {
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = NyxLightTokens.inputBase,
                unfocusedContainerColor = NyxLightTokens.inputBase,
                focusedBorderColor = NyxLightTokens.highlight,
                unfocusedBorderColor = NyxLightTokens.inputRing,
                focusedLeadingIconColor = NyxLightTokens.highlight,
                unfocusedLeadingIconColor = NyxLightTokens.highlight,
                focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
            )
        } else if (stillwater != null) {
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = stillwater.ink,
                unfocusedContainerColor = stillwater.card,
                focusedBorderColor = stillwater.glass,
                unfocusedBorderColor = stillwater.line,
                focusedLeadingIconColor = stillwater.glass,
                cursorColor = stillwater.glass,
            )
        } else {
            OutlinedTextFieldDefaults.colors()
        },
        modifier = modifier.tideField()
            .focusRequester(searchFocusRequester)
            .onFocusChanged { onSearchFocusChanged(it.isFocused) }
            .reportsTextInputFocus()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.Enter, Key.NumPadEnter -> {
                        val top = songs.firstOrNull()
                        if (!songsShown || top == null) return@onPreviewKeyEvent false
                        val index = queueSongs.indexOfFirst { it.canonicalId == top.canonicalId }
                            .coerceAtLeast(0)
                        onPlayTracks(queueSongs, index)
                        focusManager.clearFocus()
                        true
                    }
                    Key.Escape -> {
                        onQueryField(TextFieldValue(""))
                        focusManager.clearFocus()
                        true
                    }
                    else -> false
                }
            },
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        placeholder = { Text("Search library") },
        // Phone keyboard: the Search key just hides the keyboard so the ranked results show.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        trailingIcon = {
            if (queryField.text.isNotEmpty()) {
                IconButton(onClick = { onQueryField(TextFieldValue("")) }) {
                    Icon(Icons.Default.Clear, contentDescription = "Clear library search")
                }
            }
        },
    )
}

@Composable
internal fun LibrarySpotifyError(spotifyError: String, onDismiss: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            spotifyError,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) {
            Text("Dismiss")
        }
    }
}
