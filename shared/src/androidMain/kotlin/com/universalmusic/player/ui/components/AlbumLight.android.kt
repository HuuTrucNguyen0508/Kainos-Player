package com.universalmusic.player.ui.components

import coil3.request.ImageRequest
import coil3.request.allowHardware

internal actual fun ImageRequest.Builder.softwareArtwork(): ImageRequest.Builder = allowHardware(false)
