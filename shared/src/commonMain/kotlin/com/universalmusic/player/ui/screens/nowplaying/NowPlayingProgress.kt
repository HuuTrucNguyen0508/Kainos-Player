package com.universalmusic.player.ui.screens

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.key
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

// Material also finishes a cancelled drag. Clear its preview synchronously before that callback.
private class ScrubInteractionSource(
    private val source: MutableInteractionSource = MutableInteractionSource(),
) : MutableInteractionSource by source {
    var position by mutableStateOf<Float?>(null)

    override suspend fun emit(interaction: Interaction) {
        if (interaction is DragInteraction.Cancel) position = null
        source.emit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        if (interaction is DragInteraction.Cancel) position = null
        return source.tryEmit(interaction)
    }
}

@Composable
internal fun NowPlayingProgress(
    nowPlaying: StateFlow<NowPlayingState>,
    onSeek: (Long) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val visible = LocalPlayerSheet.current?.state?.visible != false
    val now = if (visible) nowPlaying.collectAsState().value else nowPlaying.value
    val trackIdentity = now.queueItemId ?: now.track?.canonicalId
    val scrub = remember(trackIdentity) { ScrubInteractionSource() }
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
        val bindings = LocalRadioBindings.current
        val location = if (bindings != null) equalizerLocation(now) else null
        // Key just the subscription. A late analysis must never replace a slider mid-gesture,
        // and a track switch must drop the previous file's bars before the next flow emits.
        val waveform = if (bindings != null && location != null) key(bindings, location) {
            remember { bindings.waveformOf(location) }.collectAsState(initial = null).value
        } else null
        SkinSlider(
            waveform = waveform,
            interaction = scrub,
            durationMs = knownDurationMs,
            isPlaying = visible && now.isPlaying,
            value = scrub.position ?: progress,
            onValueChange = { scrub.position = it },
            onValueChangeFinished = {
                scrub.position?.let { fraction ->
                    val target = (fraction * knownDurationMs).toLong()
                    scrub.position = null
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
            formatTime(displayedPositionMs(scrub.position, knownDurationMs, positionMs)),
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
