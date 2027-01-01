package com.universalmusic.player.platform

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.universalmusic.player.domain.playback.EqualizerLookup
import com.universalmusic.player.domain.playback.Levelling
import com.universalmusic.player.domain.playback.ReplayGain
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ExoPlayer wrapper that:
 * - Routes next/previous/seek (when Spotify overlay is active) to [AndroidMediaControls] / PlayerSession
 * - Keeps notification/island metadata in sync for both local ExoPlayer and Spotify backends
 * - Emits [Player.Listener] events when overlay playback state changes (ExoPlayer stays paused on silence)
 */
class KainosForwardingPlayer internal constructor(
    private val exo: ExoPlayer,
    private val levellingGain: LevellingAudioProcessor,
) : ForwardingPlayer(exo) {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()

    private var retainedForTransition = false
    private var transitionTargetUri: Uri? = null

    internal fun retainForTransition() {
        retainedForTransition = true
        transitionTargetUri = null
    }

    internal fun expectTransitionMedia(url: String) {
        transitionTargetUri = Uri.parse(url)
        releaseTransitionGuardIfArrived()
    }

    /**
     * The guard ends when the target item arrives. Left on, a later gapless crossing moves Exo
     * to a successor whose URI is not the target, and every Play is routed back to the session,
     * which already thinks it is playing, so Exo stays paused (phone trace 2026-11-13).
     */
    private fun releaseTransitionGuardIfArrived() {
        val target = transitionTargetUri ?: return
        if (retainedForTransition && exo.currentMediaItem?.localConfiguration?.uri == target) {
            retainedForTransition = false
        }
    }

    private fun retainedItemIsStale(): Boolean {
        releaseTransitionGuardIfArrived()
        return retainedForTransition
    }

    @Volatile private var spotifyActive = false
    @Volatile private var overlayPlaying = false
    @Volatile private var overlayBuffering = false
    @Volatile private var overlayPositionMs = 0L
    @Volatile private var overlayDurationMs = C.TIME_UNSET
    @Volatile private var canSkipNext = false
    @Volatile private var canSkipPrevious = false
    @Volatile private var canSeek = true
    @Volatile private var lastMediaId: String? = null
    private var artworkMediaId: String? = null
    private var artworkUri: Uri? = null
    private var artworkData: ByteArray? = null

    /** Commands here arrive from MediaSession controllers (system UI, Bluetooth, our MediaController). */
    private fun trace(message: String) =
        PlaybackTrace.log(
            "Forwarding",
            "$message | spotifyActive=$spotifyActive items=${exo.mediaItemCount} " +
                "exoState=${playbackStateName(exo.playbackState)} exoPlayWhenReady=${exo.playWhenReady}",
        )

    private val exoForwarder = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (spotifyActive) return
            val self = this@KainosForwardingPlayer
            listeners.forEach { it.onEvents(self, events) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (spotifyActive) return
            listeners.forEach { it.onIsPlayingChanged(isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (spotifyActive) return
            listeners.forEach { it.onPlaybackStateChanged(playbackState) }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (spotifyActive) return
            listeners.forEach { it.onPlayWhenReadyChanged(playWhenReady, reason) }
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            if (spotifyActive) return
            listeners.forEach { it.onAvailableCommandsChanged(getAvailableCommands()) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            releaseTransitionGuardIfArrived()
            if (spotifyActive) return
            listeners.forEach { it.onMediaItemTransition(mediaItem, reason) }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (spotifyActive) return
            listeners.forEach { it.onMediaMetadataChanged(mediaMetadata) }
        }

        override fun onTracksChanged(tracks: Tracks) = onAudioTracks(tracks)
    }

    init {
        exo.addListener(exoForwarder)
    }

    internal val audioOutput = AudioTrackOutput()

    private var levellingEnabled = true
    private var tracksKnown = false
    private var replayGain: ReplayGain? = null

    /** What levelling does to Exo's current item; null until its audio track is known. Main thread. */
    var levelling: Levelling? = null
        private set
    var onLevellingChanged: ((Levelling?) -> Unit)? = null

    fun setLevelling(enabled: Boolean) {
        levellingEnabled = enabled
        applyLevelling()
    }

    fun setEqualizer(enabled: Boolean) {
        levellingGain.equalizerEnabled = enabled
    }

    fun setEqualizerLookup(equalizer: EqualizerLookup) {
        levellingGain.equalizer = equalizer
    }

    /** Called with each item's tracks, which carry the tags; empty while the next item loads. */
    internal fun onAudioTracks(tracks: Tracks) {
        tracksKnown = !tracks.isEmpty
        replayGain = replayGainOf(tracks) ?: exo.currentMediaItem?.analysedGain()
        applyLevelling()
    }

    /** The audio sink applies the gain itself; this only reports what it does for the playing item. */
    private fun applyLevelling() {
        levellingGain.enabled = levellingEnabled
        val gainDb = replayGain?.takeIf { levellingEnabled }?.let(::androidLevellingGainDb)
        val next = when {
            !tracksKnown -> null
            !levellingEnabled -> Levelling.Off
            gainDb == null -> Levelling.Untagged
            else -> Levelling.Applied(gainDb, replayGain?.source ?: com.universalmusic.player.domain.playback.GainSource.TAGS)
        }
        if (next != levelling) {
            levelling = next
            trace("levelling=$next")
            onLevellingChanged?.invoke(next)
        }
    }

    override fun addListener(listener: Player.Listener) {
        listeners.addIfAbsent(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    fun publishSessionState(
        mediaId: String,
        metadata: MediaMetadata,
        artworkUri: Uri?,
        isPlaying: Boolean,
        buffering: Boolean,
        positionMs: Long,
        durationMs: Long?,
        canSeek: Boolean,
        canSkipNext: Boolean,
        canSkipPrevious: Boolean,
        spotifyActive: Boolean,
    ) {
        val prevPlaying = overlayPlaying
        val prevBuffering = overlayBuffering
        val prevCommands = getAvailableCommands()
        val prevDuration = overlayDurationMs
        val prevPosition = overlayPositionMs

        this.spotifyActive = spotifyActive
        this.overlayPlaying = isPlaying
        this.overlayBuffering = buffering
        this.overlayPositionMs = positionMs.coerceAtLeast(0L)
        this.overlayDurationMs = durationMs?.takeIf { it > 0 } ?: C.TIME_UNSET
        this.canSeek = canSeek
        this.canSkipNext = canSkipNext
        this.canSkipPrevious = canSkipPrevious

        if (artworkMediaId != mediaId || this.artworkUri != artworkUri) {
            artworkMediaId = mediaId
            this.artworkUri = artworkUri
            artworkData = null
        }
        // Always pin artwork from session so a missing-art track cannot keep the previous cover.
        val meta = metadata.buildUpon()
            .setArtworkUri(artworkUri)
            .setArtworkData(artworkData, artworkData?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER })
            .build()

        if (spotifyActive) {
            val placeholder = AndroidPlaybackService.silenceUri()
            val item = MediaItem.Builder()
                .setUri(placeholder)
                .setMediaId(mediaId)
                .setMediaMetadata(meta)
                .build()
            val current = exo.currentMediaItem
            val sameSilenceUri = current?.localConfiguration?.uri == placeholder
            when {
                sameSilenceUri -> {
                    val idChanged = current!!.mediaId != mediaId
                    val metaChanged = current.mediaMetadata != meta
                    if (idChanged || metaChanged) {
                        // Same silence URI: replace in place so HyperOS keeps the island.
                        exo.replaceMediaItem(0, item)
                        lastMediaId = mediaId
                        if (idChanged) {
                            listeners.forEach {
                                it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                            }
                        }
                        if (metaChanged) {
                            listeners.forEach { it.onMediaMetadataChanged(meta) }
                        }
                    }
                }
                current?.mediaId != mediaId || lastMediaId != mediaId -> {
                    exo.setMediaItem(item)
                    exo.prepare()
                    exo.playWhenReady = false
                    lastMediaId = mediaId
                    listeners.forEach {
                        it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                    }
                    listeners.forEach { it.onMediaMetadataChanged(meta) }
                }
                current != null && current.mediaMetadata != meta -> {
                    exo.replaceMediaItem(0, item)
                    listeners.forEach { it.onMediaMetadataChanged(meta) }
                }
            }
        } else if (exo.currentMediaItem != null) {
            val current = exo.currentMediaItem!!
            if (current.mediaMetadata != meta || current.mediaId != mediaId) {
                val updated = current.buildUpon()
                    .setMediaId(mediaId)
                    .setMediaMetadata(meta)
                    .build()
                exo.replaceMediaItem(exo.currentMediaItemIndex.coerceAtLeast(0), updated)
                lastMediaId = mediaId
            }
        } else if (!spotifyActive && mediaId == "kainos-idle") {
            clearRetainedMedia(notify = false)
        }

        // Always notify command / overlay changes so notification Next stays in sync for local/YT.
        notifyOverlayChanges(
            prevPlaying = prevPlaying,
            prevBuffering = prevBuffering,
            prevCommands = prevCommands,
            prevDuration = prevDuration,
            prevPosition = prevPosition,
        )
    }

    /** Apply decoded artwork only if the same media item is still current. */
    fun updateArtwork(mediaId: String, artworkUri: Uri?, artworkData: ByteArray?) {
        val current = exo.currentMediaItem ?: return
        if (current.mediaId != mediaId) return
        val currentData = current.mediaMetadata.artworkData
        val dataMatches = when {
            currentData == null -> artworkData == null
            artworkData == null -> false
            else -> currentData.contentEquals(artworkData)
        }
        if (current.mediaMetadata.artworkUri == artworkUri && dataMatches) return

        artworkMediaId = mediaId
        this.artworkUri = artworkUri
        this.artworkData = artworkData
        val metadata = current.mediaMetadata.buildUpon()
            .setArtworkUri(artworkUri)
            .setArtworkData(artworkData, artworkData?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER })
            .build()
        val updated = current.buildUpon().setMediaMetadata(metadata).build()
        val index = exo.currentMediaItemIndex.takeIf { it >= 0 } ?: return
        exo.replaceMediaItem(index, updated)
        if (spotifyActive) {
            listeners.forEach { it.onMediaMetadataChanged(metadata) }
        }
    }

    /** Position ticker only: no MediaItem swap. */
    fun updateOverlayPosition(positionMs: Long, durationMs: Long?) {
        overlayPositionMs = positionMs.coerceAtLeast(0L)
        overlayDurationMs = durationMs?.takeIf { it > 0 } ?: overlayDurationMs
    }

    fun useSpotifyAudioFocus(active: Boolean) {
        exo.setAudioAttributes(exo.audioAttributes, !active)
        if (active) exo.pause()
    }

    fun setSpotifyActive(active: Boolean) {
        if (active != spotifyActive) trace("setSpotifyActive($active)")
        val prevPlaying = overlayPlaying
        val prevBuffering = overlayBuffering
        val prevCommands = getAvailableCommands()
        val prevDuration = overlayDurationMs
        val prevPosition = overlayPositionMs
        spotifyActive = active
        if (active) {
            // Engine path (instrumented tests / Spotify start) activates overlay as playing.
            overlayPlaying = true
            overlayBuffering = false
        } else {
            overlayPlaying = false
            overlayBuffering = false
        }
        notifyOverlayChanges(prevPlaying, prevBuffering, prevCommands, prevDuration, prevPosition)
    }

    fun clearRetainedMedia(notify: Boolean = true) {
        trace("clearRetainedMedia(notify=$notify) -> exo.stop + clearMediaItems id=${exo.currentMediaItem?.mediaId}")
        val prevPlaying = overlayPlaying
        val prevBuffering = overlayBuffering
        val prevCommands = getAvailableCommands()
        val prevDuration = overlayDurationMs
        val prevPosition = overlayPositionMs
        spotifyActive = false
        overlayPlaying = false
        overlayBuffering = false
        overlayPositionMs = 0L
        overlayDurationMs = C.TIME_UNSET
        lastMediaId = null
        artworkMediaId = null
        artworkUri = null
        artworkData = null
        canSkipNext = false
        canSkipPrevious = false
        canSeek = false
        exo.stop()
        exo.clearMediaItems()
        if (notify) {
            listeners.forEach { it.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
            notifyOverlayChanges(prevPlaying, prevBuffering, prevCommands, prevDuration, prevPosition)
        }
    }

    private fun notifyOverlayChanges(
        prevPlaying: Boolean,
        prevBuffering: Boolean,
        prevCommands: Player.Commands,
        @Suppress("UNUSED_PARAMETER") prevDuration: Long,
        @Suppress("UNUSED_PARAMETER") prevPosition: Long,
    ) {
        val playing = isPlaying
        val state = playbackState
        if (prevPlaying != playing) {
            listeners.forEach { it.onIsPlayingChanged(playing) }
            listeners.forEach {
                it.onPlayWhenReadyChanged(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            }
        }
        if (prevBuffering != overlayBuffering || prevPlaying != playing) {
            listeners.forEach { it.onPlaybackStateChanged(state) }
        }
        val commands = availableCommands
        if (commands != prevCommands) {
            listeners.forEach { it.onAvailableCommandsChanged(commands) }
        }
    }

    override fun isPlaying(): Boolean =
        if (spotifyActive) overlayPlaying else super.isPlaying()

    override fun getPlaybackState(): Int = when {
        spotifyActive && overlayBuffering -> Player.STATE_BUFFERING
        spotifyActive -> Player.STATE_READY
        else -> super.getPlaybackState()
    }

    override fun getCurrentPosition(): Long =
        if (spotifyActive) overlayPositionMs else super.getCurrentPosition()

    override fun getDuration(): Long =
        if (spotifyActive) overlayDurationMs else super.getDuration()

    override fun getContentPosition(): Long = currentPosition

    override fun seekToNextMediaItem() {
        trace("seekToNextMediaItem")
        AndroidMediaControls.skipToNext()
    }

    override fun seekToPreviousMediaItem() {
        trace("seekToPreviousMediaItem")
        AndroidMediaControls.skipToPrevious()
    }

    override fun seekToNext() {
        trace("seekToNext")
        AndroidMediaControls.skipToNext()
    }

    override fun seekToPrevious() {
        trace("seekToPrevious")
        AndroidMediaControls.skipToPrevious()
    }

    override fun stop() {
        trace("stop() from controller")
        super.stop()
    }

    override fun seekTo(positionMs: Long) {
        trace("seekTo($positionMs)")
        if (spotifyActive) {
            AndroidMediaControls.seekTo(positionMs)
            overlayPositionMs = positionMs
        } else {
            super.seekTo(positionMs)
        }
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (spotifyActive) {
            seekTo(positionMs)
        } else {
            super.seekTo(mediaItemIndex, positionMs)
        }
    }

    // Legacy playFromMediaId and prepareFromMediaId both set, then prepare (or rewind an ended
    // item). Only Play may start resolution. The engine releases this guard with its real URI.
    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        if (mediaItems.singleOrNull() === carSelection) retainForTransition()
        else super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        if (mediaItem === carSelection) retainForTransition()
        else super.setMediaItem(mediaItem, resetPosition)
    }

    override fun prepare() {
        if (!retainedItemIsStale()) super.prepare()
    }

    override fun seekToDefaultPosition() {
        if (!retainedItemIsStale()) super.seekToDefaultPosition()
    }

    override fun play() {
        trace("play()")
        if (spotifyActive || retainedItemIsStale()) {
            AndroidMediaControls.play()
        } else {
            // After clearQueue the session owns transport; do not revive retained Exo items.
            if (exo.mediaItemCount == 0) {
                AndroidMediaControls.play()
            } else {
                super.play()
            }
        }
    }

    override fun pause() {
        trace("pause()")
        if (spotifyActive) {
            AndroidMediaControls.pause()
        } else {
            // Empty Exo playlist: do not treat as a user pause. MediaController silence
            // setup and clearQueue leftovers must not cancel PlayerSession buffering.
            if (exo.mediaItemCount == 0) return
            super.pause()
        }
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        trace("setPlayWhenReady($playWhenReady)")
        if (retainedItemIsStale() && playWhenReady) {
            AndroidMediaControls.play()
        } else if (spotifyActive) {
            if (playWhenReady) AndroidMediaControls.play() else AndroidMediaControls.pause()
        } else if (exo.mediaItemCount == 0) {
            // Play while empty routes to the session. Pause while empty must no-op so
            // internal MediaController prepare/pause cannot cancel a buffering start.
            if (playWhenReady) AndroidMediaControls.play()
        } else {
            super.setPlayWhenReady(playWhenReady)
        }
    }

    override fun getPlayWhenReady(): Boolean =
        if (spotifyActive) overlayPlaying else super.getPlayWhenReady()

    override fun isCommandAvailable(command: Int): Boolean = when (command) {
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        -> canSkipNext
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        -> canSkipPrevious
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
        -> canSeek
        // The item after the current one is a gapless successor the session owns, not a queue to jump into.
        Player.COMMAND_SEEK_TO_MEDIA_ITEM -> false
        else -> super.isCommandAvailable(command)
    }

    override fun getAvailableCommands(): Player.Commands {
        val builder = super.getAvailableCommands().buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            .remove(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        if (!canSkipNext) {
            builder.remove(Player.COMMAND_SEEK_TO_NEXT)
            builder.remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        if (!canSkipPrevious) {
            builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        }
        if (!canSeek) {
            builder.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        }
        return builder.build()
    }
}
