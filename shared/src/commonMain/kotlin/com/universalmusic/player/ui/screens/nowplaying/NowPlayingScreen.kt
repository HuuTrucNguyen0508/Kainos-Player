package com.universalmusic.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.universalmusic.player.app.AppContainer
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.SleepTimerMode
import com.universalmusic.player.domain.playback.friendlyPlaybackMessage
import com.universalmusic.player.ui.LocalPlayerSheet
import com.universalmusic.player.ui.components.RadioReasonLine
import com.universalmusic.player.ui.components.rememberAlbumLight
import com.universalmusic.player.ui.components.skinAlbumLight
import com.universalmusic.player.ui.components.skinGround
import com.universalmusic.player.ui.theme.LocalKainosPalette
import com.universalmusic.player.ui.theme.LocalSkinTokens
import com.universalmusic.player.ui.theme.Skin
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun NowPlayingScreen(
    container: AppContainer,
    onOpenQueue: () -> Unit,
    compact: Boolean = false,
    onClose: (() -> Unit)? = null,
    /** A wide, short pane (a band docked to the top or bottom): cover on the left, controls beside it. */
    band: Boolean = false,
    /** The band's hide arrow, pointing at the edge it is docked to. */
    closeIcon: ImageVector = Icons.Default.KeyboardArrowDown,
) {
    // The shared song menu, and the album and artist links; without it the title is plain.
    val sheet = LocalPlayerSheet.current
    val detailsReady = sheet?.detailsReady ?: true
    val trackActions = LocalTrackActions.current
    val scope = rememberCoroutineScope()
    val presenter = remember(container) { NowPlayingPresenter.from(container, scope) }
    val ui by presenter.state.collectAsState()
    val remote by container.remoteControl.state.collectAsState()
    val remoteDevice = remote.selected
    // Read only so that Next follows a station that starts or ends without a queue change.
    val station by remember(container) {
        container.player.station.map { it?.id to it?.dry }.distinctUntilChanged()
    }.collectAsState(null)
    val track = ui.now.track
    // Identity stays fixed across metadata/artwork refresh for the same queue entry.
    val trackIdentity = ui.trackIdentity
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    val equalizerLocation = ui.equalizerLocation
    var showEqualizer by rememberEqualizerOpenState(equalizerLocation != null)
    val settings by presenter.settings.collectAsState()
    var showMatchCorrectionDialog by remember { mutableStateOf(false) }
    var showAudioDetails by remember(trackIdentity) { mutableStateOf(false) }
    var showErrorDiagnostics by remember(ui.now.error) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    // Signature: the cover's own color glows behind the artwork (scheme accent when there is none).
    val tide = com.universalmusic.player.ui.theme.isTidelight() && remoteDevice == null
    val albumLight = if (tide) Color.Transparent else rememberAlbumLight(if (remoteDevice != null) remoteDevice.artwork?.url else track?.artwork?.url).value
    // The glow is centred on wherever the cover actually sits (phone, desktop pane, scrolled details).
    var screenBounds by remember { mutableStateOf<Rect?>(null) }
    var artBounds by remember { mutableStateOf<Rect?>(null) }
    val horizontalPad = if (compact) 16.dp else 20.dp
    val availability = visibleAvailability(ui.availability)

    Box(
        Modifier
            .fillMaxSize()
            .skinGround()
            .onGloballyPositioned {
                screenBounds = if (sheet == null) it.boundsInRoot() else Rect(Offset.Zero, it.size.toSize())
            },
    ) {
        if (!tide) PlayerLight(albumLight, screenBounds, artBounds)
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val shortScreen = maxHeight < 640.dp
            // Tall enough: the first screen holds artwork, transport, secondary actions, and the
            // provider/quality footer, with artwork absorbing spare height. Availability, audio
            // details, diagnostics, and Spotify output scroll below. Short screens scroll it all.
            val pinControls = !shortScreen
            val verticalPad = if (compact) 12.dp else 16.dp
            val artMax = when {
                compact -> 340.dp
                shortScreen -> 220.dp
                else -> 360.dp
            }
            val primaryModifier = if (pinControls) {
                Modifier
                    .fillMaxWidth()
                    .height(maxHeight - verticalPad * 2)
            } else {
                Modifier.fillMaxWidth()
            }

            val scrollState = rememberScrollState()
            LaunchedEffect(sheet?.state?.visible) {
                if (sheet != null && !sheet.state.visible) scrollState.scrollTo(0)
            }
            // Expanded details and diagnostics live below the first screen; bring them into view.
            LaunchedEffect(showAudioDetails, showErrorDiagnostics) {
                if (showAudioDetails || showErrorDiagnostics) {
                    scrollState.animateScrollTo(scrollState.maxValue)
                }
            }

            // Each piece is placed once: stacked in the pane, or spread over the zones of a wide band.
            val titleBlock: @Composable ColumnScope.() -> Unit = {
                NowPlayingTitle(track, trackIdentity, trackActions, ui.queue)
            }
            val progressBlock: @Composable ColumnScope.() -> Unit = {
                NowPlayingProgress(
                    nowPlaying = presenter.nowPlaying,
                    onSeek = presenter::seekTo,
                )
            }
            val transportBlock: @Composable (primary: Modifier, secondary: Modifier) -> Unit = { primary, secondary ->
                NowPlayingTransport(
                    track = track,
                    isPlaying = ui.now.isPlaying,
                    buffering = ui.now.buffering,
                    favorite = ui.now.favorite,
                    queue = ui.queue,
                    repeat = ui.repeat,
                    shuffle = ui.shuffle,
                    sleepActive = ui.sleepTimer.active,
                    sleepRemainingLabel = ui.sleepRemainingLabel,
                    scheme = scheme,
                    onPrevious = presenter::skipToPrevious,
                    onTogglePlayPause = presenter::togglePlayPause,
                    onNext = presenter::skipToNext,
                    canSkipNext = remember(station) { { presenter.canSkipNext() } },
                    onToggleFavorite = { track?.let(presenter::toggleFavorite) },
                    onCycleRepeat = presenter::cycleRepeat,
                    onToggleShuffle = presenter::toggleShuffle,
                    onOpenQueue = onOpenQueue,
                    onOpenSleepTimer = { showSleepTimerDialog = true },
                    equalizerAvailable = detailsReady && ui.equalizerLocation != null,
                    equalizerOn = settings.perTrackEqualizer,
                    onOpenEqualizer = { showEqualizer = true },
                    primaryModifier = primary,
                    secondaryModifier = secondary,
                )
            }
            val volumeBlock: @Composable () -> Unit = {
                NowPlayingVolume(
                    volume = presenter.volume,
                    scheme = scheme,
                    onDragVolume = presenter::setVolume,
                    onCommitVolume = presenter::setPlaybackVolume,
                )
            }
            val providerBlock: @Composable ColumnScope.() -> Unit = {
                ProviderQualityRow(
                    // Before a restored track resolves, name its own source instead of nothing.
                    providerName = ui.providerName,
                    qualityLabel = ui.qualityLabel,
                    qualityClass = ui.qualityClass,
                    syncWarning = ui.now.syncWarning,
                    hasDetails = ui.detailLines.isNotEmpty(),
                    detailsExpanded = showAudioDetails,
                    onToggleDetails = { showAudioDetails = !showAudioDetails },
                    modifier = Modifier.padding(top = 8.dp),
                )
                ui.actualSourceLabel?.let { label ->
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            val errorBlock: @Composable () -> Unit = {
                ui.now.error?.let { raw ->
                    NowPlayingErrorBlock(
                        message = friendlyPlaybackMessage(raw),
                        showDiagnostics = showErrorDiagnostics,
                        hasFallbacks = !ui.now.resolved?.fallbacks.isNullOrEmpty(),
                        scheme = scheme,
                        onRetry = presenter::retryPlayback,
                        onTryAnother = presenter::tryAnotherSource,
                        onToggleDiagnostics = { showErrorDiagnostics = !showErrorDiagnostics },
                    )
                }
            }
            val trackSection: @Composable ColumnScope.() -> Unit = {
                titleBlock()
                Spacer(Modifier.height(12.dp))
                progressBlock()
                Spacer(Modifier.height(8.dp))
                transportBlock(Modifier.fillMaxWidth(), Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                volumeBlock()
                providerBlock()
                errorBlock()
            }
            val remoteLines: @Composable ColumnScope.() -> Unit = {
                if (remote.available) {
                    NowPlayingDeviceChip(
                        remote = remote,
                        onSelect = container.remoteControl::select,
                        onContinue = { container.remoteControl.playHere(it) },
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                remote.message?.let { note ->
                    RemoteMessageLine(note.text, onDismiss = { container.remoteControl.dismissMessage(note.id) })
                    Spacer(Modifier.height(12.dp))
                }
            }
            val detailSection: @Composable ColumnScope.() -> Unit = {
                availability?.let { info ->
                    NowPlayingAvailabilityLine(
                        info = info,
                        scheme = scheme,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (ui.canCorrectMatch && track != null) {
                    TextButton(
                        onClick = { showMatchCorrectionDialog = true },
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Text("Change YouTube match")
                    }
                }

                if (showAudioDetails && ui.detailLines.isNotEmpty()) {
                    NowPlayingDetailLines(ui.detailLines, scheme)
                }

                if (ui.now.error != null && showErrorDiagnostics) {
                    Text(
                        ui.now.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                NowPlayingSpotifyOutput(
                    visible = ui.showSpotifyOutput,
                    scope = scope,
                    settings = presenter.settings,
                    scheme = scheme,
                    getConnectDevices = container.spotify::getConnectDevices,
                    updateSettings = container::updateSettings,
                )
            }

            if (tide) {
                val canSkip = remember(station, ui.queue) { presenter.canSkipNext() }
                TidePlayer(ui, presenter, trackActions, scrollState, canSkip, onClose, onOpenQueue,
                    onSleep = { showSleepTimerDialog = true },
                    onEq = if (detailsReady && equalizerLocation != null) ({ showEqualizer = true }) else null,
                    eqOn = settings.perTrackEqualizer,
                    above = remoteLines,
                    below = {
                        errorBlock()
                        providerBlock()
                        if (detailsReady) detailSection()
                    })
            } else if (band && remoteDevice == null) {
                val bandArtMax = minOf(maxWidth * .3f, 360.dp)
                val zoned = maxWidth >= NowPlayingBandZonesMinWidth
                val bandArtwork: @Composable () -> Unit = {
                    NowPlayingArtworkFrame(
                        title = track?.title,
                        artwork = track?.artwork,
                        light = albumLight,
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(max = bandArtMax)
                            .aspectRatio(1f, matchHeightConstraintsFirst = true)
                            .onGloballyPositioned { artBounds = it.boundsInRoot() },
                    )
                }
                Box(Modifier.fillMaxSize()) {
                    if (zoned) {
                        // Stretched across an ultrawide, one column of controls puts a 3000dp seek bar
                        // under the cover. Three zones keep each control at a width a hand can travel.
                        Row(
                            Modifier.fillMaxSize().padding(start = 20.dp, end = 56.dp, top = 18.dp, bottom = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(40.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.fillMaxHeight(),
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                bandArtwork()
                                Column(
                                    Modifier.width(BandTrackColumnWidth).verticalScroll(rememberScrollState()),
                                ) {
                                    remoteLines()
                                    titleBlock()
                                    providerBlock()
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                Column(
                                    Modifier.widthIn(max = BandTransportMaxWidth).fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    progressBlock()
                                    Spacer(Modifier.height(8.dp))
                                    transportBlock(Modifier.width(BandPrimaryTransportWidth), Modifier.width(BandSecondaryActionsWidth))
                                }
                            }
                            Box(Modifier.width(BandDetailColumnWidth).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                                Column(Modifier.fillMaxWidth().verticalScroll(scrollState)) {
                                    volumeBlock()
                                    detailSection()
                                    errorBlock()
                                }
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxSize().padding(start = 20.dp, end = 56.dp, top = 18.dp, bottom = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            bandArtwork()
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                                Column(Modifier.fillMaxWidth().verticalScroll(scrollState)) {
                                    remoteLines()
                                    trackSection()
                                    detailSection()
                                }
                            }
                        }
                    }
                    if (onClose != null) {
                        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                            Icon(closeIcon, contentDescription = "Hide now playing")
                        }
                    }
                }
            } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = horizontalPad, vertical = verticalPad),
            ) {
                Column(primaryModifier) {
                    if (onClose != null) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .align(Alignment.Start)
                                .padding(bottom = 8.dp),
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = "Close now playing",
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    remoteLines()

                    if (remoteDevice != null) {
                        key(remoteDevice.deviceId) {
                            RemoteNowPlaying(
                                device = remoteDevice,
                                transferring = remote.transferring,
                                artMax = artMax,
                                expand = pinControls,
                                compact = compact,
                                light = albumLight,
                                onArtPositioned = { if (sheet == null) artBounds = it },
                                onSend = container.remoteControl::send,
                                onPlayHere = { container.remoteControl.playHere() },
                            )
                        }
                    } else {
                        NowPlayingArtwork(
                            title = track?.title,
                            artwork = track?.artwork,
                            artMax = artMax,
                            expand = pinControls,
                            compact = compact,
                            light = albumLight,
                            onPositioned = { if (sheet == null) artBounds = it },
                        )

                        Spacer(Modifier.height(if (compact) 18.dp else 24.dp))

                        trackSection()
                    }
                }

                if (detailsReady && remoteDevice != null) {
                    RemoteQueue(
                        device = remoteDevice,
                        enabled = remoteDevice.connected && remoteDevice.hasPlayer && !remote.transferring,
                        onSend = container.remoteControl::send,
                    )
                } else if (detailsReady) {
                    detailSection()
                }

                Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            }
            }
        }

        if (showSleepTimerDialog) {
            SleepTimerDialog(
                active = ui.sleepTimer.active,
                remainingMs = ui.sleepTimer.remainingMs,
                endOfTrack = ui.sleepTimer.mode is SleepTimerMode.EndOfTrack,
                canEndOfTrack = track != null,
                onDismiss = { showSleepTimerDialog = false },
                onDuration = { ms ->
                    presenter.startSleepDuration(ms)
                    showSleepTimerDialog = false
                },
                onEndOfTrack = {
                    presenter.startSleepEndOfTrack()
                    showSleepTimerDialog = false
                },
                onCancel = {
                    presenter.cancelSleepTimer()
                    showSleepTimerDialog = false
                },
            )
        }

        if (detailsReady && showEqualizer && equalizerLocation != null) {
            EqualizerDialog(
                location = equalizerLocation,
                title = track?.title.orEmpty(),
                enabled = settings.perTrackEqualizer,
                observe = { container.trackEqualizer(equalizerLocation) },
                preview = container::previewEqualizer,
                save = container::saveEqualizer,
                onEnabledChange = { on -> scope.launch { container.updateSettings { it.copy(perTrackEqualizer = on) } } },
                onDismiss = { showEqualizer = false },
            )
        }

        if (showMatchCorrectionDialog && track != null) {
            YouTubeMatchCorrectionDialog(
                track = track,
                currentVideoId = ui.availability?.youtubeVideoId,
                onDismiss = { showMatchCorrectionDialog = false },
                onSelect = { videoId ->
                    container.setYouTubeMatchOverride(track, videoId)
                    showMatchCorrectionDialog = false
                },
                onClear = {
                    container.clearYouTubeMatchOverride(track)
                    showMatchCorrectionDialog = false
                },
                searchCandidates = { query ->
                    container.searchYouTubeMatchCandidates(track, query)
                },
            )
        }
    }
}

/** A band at least this wide splits into cover and title, transport, and volume with details. */
internal val NowPlayingBandZonesMinWidth = 1600.dp
private val BandTrackColumnWidth = 320.dp
private val BandTransportMaxWidth = 880.dp
private val BandPrimaryTransportWidth = 360.dp
private val BandSecondaryActionsWidth = 480.dp
private val BandDetailColumnWidth = 360.dp

@Composable
internal fun PlayerLight(light: Color, screen: Rect?, art: Rect?) {
    val sheet = LocalPlayerSheet.current
    if (sheet == null) {
        val center = albumLightCenter(screen, art)
        Box(Modifier.fillMaxSize().skinAlbumLight(light, center.x, center.y))
    } else if (LocalSkinTokens.current.skin == Skin.FOLIO) {
        val dark = LocalKainosPalette.current.isDark
        Box(Modifier.fillMaxSize().graphicsLayer().movingAlbumLight(light, dark) { albumLightCenter(screen, sheet.cover()) })
    }
}

// Match Folio's albumLight falloff while moving only the shader origin during a drag.
private fun Modifier.movingAlbumLight(light: Color, dark: Boolean, center: () -> Offset) = drawWithCache {
    val opacity = if (dark) .55f else .45f
    val colors = listOf(1f, .844f, .5f, .156f, 0f).map { light.copy(alpha = opacity * it) }
    val glow = Brush.radialGradient(colors, Offset.Zero, size.maxDimension * .75f)
    onDrawBehind {
        val point = center()
        val origin = Offset(size.width * point.x, size.height * point.y)
        translate(origin.x, origin.y) {
            drawRect(glow, topLeft = -origin, size = size)
        }
    }
}

private fun albumLightCenter(screen: Rect?, art: Rect?): Offset {
    if (screen == null || art == null || screen.width <= 0f || screen.height <= 0f) {
        return Offset(0.5f, 0.32f)
    }
    return Offset(
        (art.center.x - screen.left) / screen.width,
        (art.center.y - screen.top) / screen.height,
    )
}

private val NowPlayingLinkStyles = TextLinkStyles(
    hoveredStyle = SpanStyle(textDecoration = TextDecoration.Underline),
    focusedStyle = SpanStyle(textDecoration = TextDecoration.Underline),
)

/** The artists, each a link to its page when the menu can open pages. */
private fun nowPlayingArtistLine(track: Track, actions: TrackActionsPresenter?): AnnotatedString = buildAnnotatedString {
    val canOpen = actions != null && actions.artistPages(track).isNotEmpty()
    track.artists.filter { it.name.isNotBlank() }.forEachIndexed { index, artist ->
        if (index > 0) append(", ")
        if (canOpen) {
            withLink(LinkAnnotation.Clickable("artist:$index", NowPlayingLinkStyles) { actions!!.goTo(artist.page()) }) {
                append(artist.name)
            }
        } else {
            append(artist.name)
        }
    }
}

/** The album's title, a link to its page when it has one. */
private fun nowPlayingAlbumLine(track: Track, album: String, actions: TrackActionsPresenter?): AnnotatedString = buildAnnotatedString {
    val page = actions?.albumPage(track)
    if (page != null) {
        withLink(LinkAnnotation.Clickable("album", NowPlayingLinkStyles) { actions.goTo(page) }) { append(album) }
    } else {
        append(album)
    }
}

@Composable
internal fun NowPlayingTitle(
    track: Track?,
    trackIdentity: String?,
    trackActions: TrackActionsPresenter?,
    queue: PlaybackQueue,
) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            track?.title ?: "Nothing playing",
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Start,
            modifier = Modifier.weight(1f),
        )
        if (track != null && trackActions != null) {
            var menuOpen by remember(trackIdentity) { mutableStateOf(false) }
            TrackActionsMenuButton(track, trackActions, menuOpen, { menuOpen = it })
        }
    }
    Text(
        track?.let { nowPlayingArtistLine(it, trackActions) }
            ?: AnnotatedString("Pick a track from Home, Search, or Library"),
        style = MaterialTheme.typography.bodyLarge,
        color = scheme.onSurfaceVariant,
        maxLines = if (track == null) 2 else 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
    )
    track?.album?.title?.takeIf { it.isNotBlank() }?.let { album ->
        Text(
            nowPlayingAlbumLine(track, album, trackActions),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (track != null) TrackRadioReason(track, queue)
}

@Composable
internal fun TrackRadioReason(track: Track, queue: PlaybackQueue) {
    val station = LocalRadioBindings.current?.station?.collectAsState()?.value
    val reason = remember(station?.reasons, queue.items, track.canonicalId) {
        station?.reasonsIn(queue)?.get(track.canonicalId)?.line()
    }
    if (reason != null) RadioReasonLine(reason)
}
