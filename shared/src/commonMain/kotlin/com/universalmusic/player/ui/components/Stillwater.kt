package com.universalmusic.player.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.universalmusic.player.ui.theme.Stillwater

@Composable
internal expect fun StillwaterGround(modifier: Modifier, content: @Composable () -> Unit)

@Composable
internal fun StillwaterSheet(modifier: Modifier, dense: Boolean, content: @Composable BoxScope.() -> Unit) {
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        modifier.clip(shape).drawBehind {
            if (dense) drawRect(Stillwater.slab)
            else drawRect(Brush.horizontalGradient(listOf(Stillwater.slab, Stillwater.veil)))
        }.border(1.dp, Stillwater.palette.hair, shape),
    ) {
        CompositionLocalProvider(LocalContentColor provides Stillwater.text) { content() }
    }
}
