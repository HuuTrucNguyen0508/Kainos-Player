package com.universalmusic.player.ui.screens

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.universalmusic.player.ui.LocalPlayerSheet
import com.universalmusic.player.ui.components.QuietSeekRail
import com.universalmusic.player.ui.components.SkinSlider
import com.universalmusic.player.ui.theme.LocalSkinTokens
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.universalmusic.player.domain.playback.NowPlayingState
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun NowPlayingProgress(
    nowPlaying: StateFlow<NowPlayingState>,
    onSeek: (Long) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val visible = LocalPlayerSheet.current?.state?.visible != false
    val now = if (visible) nowPlaying.collectAsState().value else nowPlaying.value
    val trackIdentity = now.queueItemId ?: now.track?.canonicalId
    var scrubPosition by remember(trackIdentity) { mutableStateOf<Float?>(null) }
    val positionMs = now.positionMs
    val knownDurationMs = knownDurationMs(now.durationMs, now.track?.durationMs)
    val progress = playbackProgress(positionMs, knownDurationMs)
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (visible && now.buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (knownDurationMs == null) {
        // No length yet (e.g. a restored Android folder track before it plays): a bar
        // pinned at 0 beside a running position reads as broken, so draw a quiet rail.
        Box(
            Modifier
                .fillMaxWidth()
                .height(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            QuietSeekRail()
        }
    } else {
        SkinSlider(
            durationMs = knownDurationMs,
            isPlaying = visible && now.isPlaying,
            value = scrubPosition ?: progress,
            onValueChange = { scrubPosition = it },
            onValueChangeFinished = {
                scrubPosition?.let { fraction ->
                    val target = (fraction * knownDurationMs).toLong()
                    scrubPosition = null
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onSeek(target)
                }
            },
            enabled = now.resolved != null && !now.buffering,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val nyx = LocalSkinTokens.current.skin == com.universalmusic.player.ui.theme.Skin.NYX
    val timeStyle = if (nyx) {
        MaterialTheme.typography.labelSmall
    } else {
        MaterialTheme.typography.titleSmall.copy(fontFamily = LocalSkinTokens.current.display, fontFeatureSettings = "tnum")
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            formatTime(displayedPositionMs(scrubPosition, knownDurationMs, positionMs)),
            style = timeStyle,
            color = if (nyx) scheme.onSurfaceVariant else scheme.onSurface,
        )
        if (now.buffering) {
            Text(
                "Loading audio…",
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                style = timeStyle,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            knownDurationMs?.let(::formatTime) ?: "Length shown once playing",
            style = timeStyle,
            color = scheme.onSurfaceVariant,
        )
    }
}
