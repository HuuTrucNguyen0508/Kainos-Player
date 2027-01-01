package com.universalmusic.player.ui.screens

import com.universalmusic.player.data.cache.DownloadItemState
import com.universalmusic.player.data.cache.HEARTED_AUDIO_CACHE_PROVIDER_PREFIX
import com.universalmusic.player.data.cache.resolveTrackAvailability
import com.universalmusic.player.data.cache.PlaybackSourceKind
import com.universalmusic.player.data.cache.TrackAvailability
import com.universalmusic.player.data.cache.TrackAvailabilityInfo
import com.universalmusic.player.data.settings.AppSettings
import com.universalmusic.player.domain.matching.track
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackQueue
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.ProviderState
import com.universalmusic.player.domain.model.QualityConfidence
import com.universalmusic.player.domain.model.QualityTier
import com.universalmusic.player.domain.model.RepeatMode
import com.universalmusic.player.domain.model.ResolvedPlayback
import com.universalmusic.player.domain.model.SourceFallbackEvent
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.model.spotifyPlaybackQuality
import com.universalmusic.player.domain.playback.AudioOutputFormat
import com.universalmusic.player.domain.playback.GainSource
import com.universalmusic.player.domain.playback.Levelling
import com.universalmusic.player.domain.playback.NowPlayingState
import com.universalmusic.player.domain.playback.SleepTimerMode
import com.universalmusic.player.domain.playback.SleepTimerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NowPlayingContentTest {
    @Test
    fun sleepLabelSaysFadingOutDuringTheFade() {
        val duration = SleepTimerState(active = true, mode = SleepTimerMode.Duration(300_000L), remainingMs = 24_000L)
        assertEquals("Sleep · 0:24", sleepTimerRemainingLabel(duration))
        assertEquals("Fading out · 0:24", sleepTimerRemainingLabel(duration.copy(fading = true)))
        val endOfTrack = SleepTimerState(active = true, mode = SleepTimerMode.EndOfTrack, fading = true)
        assertEquals("Fading out · end of track", sleepTimerRemainingLabel(endOfTrack))
        assertNull(sleepTimerRemainingLabel(SleepTimerState()))
    }

    @Test
    fun qualityLabelsForSpotifyFlacAndUnknown() {
        val spotify = AudioQuality(
            tier = QualityTier.STANDARD,
            sampleRateHz = 44_100,
            bitDepth = 16,
            confidence = QualityConfidence.UNKNOWN,
        )
        assertEquals("Unknown", nowPlayingQualityLabel(spotify, hasTrack = true, hasResolved = true))
        assertTrue(spotify.technicalDetail!!.contains("16-bit"))
        assertTrue(spotify.technicalDetail!!.contains("44.1 kHz"))

        val flac = AudioQuality(
            tier = QualityTier.LOSSLESS,
            codec = "flac",
            sampleRateHz = 96_000,
            bitDepth = 24,
        )
        assertEquals("Lossless · FLAC · 24-bit · 96 kHz", nowPlayingQualityLabel(flac, hasTrack = true, hasResolved = true))

        val unknown = AudioQuality(tier = QualityTier.HIGH, confidence = QualityConfidence.UNKNOWN)
        assertEquals("Unknown", nowPlayingQualityLabel(unknown, hasTrack = true, hasResolved = true))
        assertEquals("quality checked on play", nowPlayingQualityLabel(null, hasTrack = true, hasResolved = false))
        assertNull(nowPlayingQualityLabel(null, hasTrack = false, hasResolved = false))
    }

    @Test
    fun spotifyDecodeIsOnlyATypicalFormatAndCacheUsesItsOwnQuality() {
        val song = track("Ghost", "Suisei", provider = ProviderId.SPOTIFY, canonicalId = "spotify:ghost")
        val spotify = song.sources.single().copy(quality = spotifyPlaybackQuality)
        val cache = spotify.copy(
            provider = ProviderId.LOCAL,
            providerTrackId = "${HEARTED_AUDIO_CACHE_PROVIDER_PREFIX}video",
            handle = PlaybackHandle.Url("file:///cache/ghost.opus"),
            quality = AudioQuality(QualityTier.HIGH, "opus", bitrateKbps = 160),
        )
        val cachedSong = song.copy(sources = listOf(spotify, cache))
        val availability = resolveTrackAvailability(cachedSong)
        val now = NowPlayingState(
            track = cachedSong,
            resolved = ResolvedPlayback(cachedSong, spotify, listOf(cache), "Preferred Spotify"),
            outputFormat = AudioOutputFormat("mpv", 48_000, "float", 2),
        )
        val stream = audioSignalPath(now, availability)
        assertEquals("Playing from Spotify stream", stream.actualSourceLabel)
        assertEquals("High · assumed · 16-bit · 44.1 kHz", stream.qualityLabel)
        assertEquals(QualityClass.Lossy, stream.qualityClass)
        assertTrue(stream.sourceNotes.any { "typically 16-bit · 44.1 kHz" in it })
        assertEquals("Spotify Connect does not report the output format", stream.output)

        val fallback = SourceFallbackEvent(ProviderId.SPOTIFY, ProviderId.LOCAL, "Switched to cached audio")
        val match = audioSignalPath(now.copy(
            resolved = ResolvedPlayback(cachedSong, cache, emptyList(), fallback.message),
            fallback = fallback,
        ), availability)
        assertEquals("Playing from YouTube match cache", match.actualSourceLabel)
        assertEquals("High · OPUS · 160 kbps", match.qualityLabel)
        assertEquals(listOf(match.qualityLabel, fallback.message), match.sourceNotes)
        assertNull(match.equalizerLocation)
        assertEquals("mpv output · float · 48 kHz · Stereo", match.output)
    }

    @Test
    fun unresolvedAndUnknownFormatsNeverBorrowThePreviousOutput() {
        val song = track("Ghost", "Suisei", provider = ProviderId.YOUTUBE_MUSIC)
        val now = NowPlayingState(track = song, outputFormat = AudioOutputFormat("mpv", 48_000, "float", 2))
        val pending = audioSignalPath(now, null)
        assertEquals(listOf("Source chosen on Play"), pending.sourceNotes)
        assertNull(pending.actualSourceLabel)
        assertEquals("Output format unavailable", pending.output)
        val source = song.sources.single().copy(quality = null)
        val stream = audioSignalPath(now.copy(
            resolved = ResolvedPlayback(song, source, emptyList(), ""),
            outputFormat = AudioOutputFormat("AudioTrack", 0, " ", 0),
        ), null)
        assertEquals("Playing from YouTube stream", stream.actualSourceLabel)
        assertEquals("Unknown", stream.qualityLabel)
        assertEquals(listOf("Source format unknown"), stream.sourceNotes)
        assertEquals("AudioTrack output format unavailable", stream.output)
    }

    @Test
    fun shuffleAndRepeatDisplay() {
        val off = repeatDisplay(RepeatMode.OFF)
        assertFalse(off.active)
        assertFalse(off.one)
        assertEquals("Repeat: off", off.tooltip)
        assertEquals("Repeat off. Change repeat mode", off.contentDescription)

        val all = repeatDisplay(RepeatMode.ALL)
        assertTrue(all.active)
        assertFalse(all.one)
        assertEquals("Repeat: all", all.tooltip)

        val one = repeatDisplay(RepeatMode.ONE)
        assertTrue(one.active)
        assertTrue(one.one)
        assertEquals("Repeat one. Change repeat mode", one.contentDescription)

        val on = shuffleDisplay(true)
        assertTrue(on.on)
        assertEquals("Shuffle on", on.tooltip)
        assertEquals("Turn shuffle off", on.contentDescription)
        val quiet = shuffleDisplay(false)
        assertFalse(quiet.on)
        assertEquals("Shuffle off", quiet.tooltip)
        assertEquals("Turn shuffle on", quiet.contentDescription)
    }

    @Test
    fun progressAndClockFormatting() {
        assertEquals("0:00", formatTime(0))
        assertEquals("1:05", formatTime(65_000))
        assertEquals("0:00", formatTime(-50))
        assertEquals(0f, playbackProgress(1_000, null))
        assertEquals(0.5f, playbackProgress(30_000, 60_000))
        assertEquals(1f, playbackProgress(90_000, 60_000))
        assertEquals(15_000L, displayedPositionMs(0.25f, 60_000, positionMs = 1))
        assertEquals(1L, displayedPositionMs(null, 60_000, positionMs = 1))
        assertEquals(90_000L, knownDurationMs(null, 90_000))
        assertNull(knownDurationMs(0, 0))
        assertEquals(0.46f, volumeAfterScroll(0.5f, scrollY = 1f)!!, absoluteTolerance = 0.0001f)
        assertNull(volumeAfterScroll(0.5f, scrollY = 0f))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingPresenterTest {
    @Test
    fun qualityLabelUpdatesWithoutRebuildingOnPositionTicks() = runTest(UnconfinedTestDispatcher()) {
        val song = track("Song", "Artist", provider = ProviderId.SPOTIFY, canonicalId = "spotify:song")
        val now = MutableStateFlow(NowPlayingState(track = song, positionMs = 1_000))
        val presenter = nowPlayingPresenter(nowPlaying = now)
        assertEquals("quality checked on play", presenter.state.value.signalPath.qualityLabel)
        assertEquals("Spotify", presenter.state.value.signalPath.providerName)

        val settled = presenter.state.value
        now.value = now.value.copy(positionMs = 20_000)
        assertEquals(settled, presenter.state.value)
        assertEquals(20_000, presenter.nowPlaying.value.positionMs)

        val flac = AudioQuality(
            tier = QualityTier.LOSSLESS,
            codec = "flac",
            sampleRateHz = 96_000,
            bitDepth = 24,
        )
        now.value = now.value.copy(
            resolved = ResolvedPlayback(
                track = song,
                source = PlaybackSource(
                    provider = ProviderId.LOCAL,
                    providerTrackId = "local-song",
                    quality = flac,
                    isPlayable = true,
                    handle = PlaybackHandle.Url("file:///tmp/song.flac"),
                ),
                fallbacks = emptyList(),
                reason = "local file",
            ),
        )
        assertEquals("Lossless · FLAC · 24-bit · 96 kHz", presenter.state.value.signalPath.qualityLabel)
        assertEquals("Playing from local file", presenter.state.value.signalPath.actualSourceLabel)
        assertEquals("Output format unavailable", presenter.state.value.signalPath.output)
        now.value = now.value.copy(outputFormat = AudioOutputFormat("mpv", 48_000, "float", 2))
        assertEquals("mpv output · float · 48 kHz · Stereo", presenter.state.value.signalPath.output)
        assertEquals("Lossless · FLAC · 24-bit · 96 kHz", presenter.state.value.signalPath.qualityLabel)
        now.value = now.value.copy(outputFormat = AudioOutputFormat("AudioTrack", 44_100, null, null))
        assertEquals("AudioTrack output · 44.1 kHz", presenter.state.value.signalPath.output)
        now.value = now.value.copy(resolved = ResolvedPlayback(song, song.sources.first(), emptyList(), "Spotify"))
        assertEquals("Spotify Connect does not report the output format", presenter.state.value.signalPath.output)
        assertEquals(RepeatMode.OFF, presenter.state.value.queue.repeat)
        assertFalse(presenter.state.value.shuffle.on)
    }

    @Test
    fun detailsSayWhatLevellingDidToThisTrack() = runTest(UnconfinedTestDispatcher()) {
        val now = MutableStateFlow(NowPlayingState(track = track("Song", "Artist", provider = ProviderId.LOCAL, canonicalId = "local:song")))
        val presenter = nowPlayingPresenter(nowPlaying = now)
        assertEquals(listOf("Source chosen on Play"), presenter.state.value.signalPath.sourceNotes)
        val song = now.value.track!!
        now.value = now.value.copy(resolved = ResolvedPlayback(song, song.sources.first(), emptyList(), "Local"))
        val expected = mapOf(
            Levelling.Applied(-6.04) to "Volume levelled by -6.0 dB from ReplayGain tags",
            Levelling.Applied(2.46) to "Volume levelled by +2.5 dB from ReplayGain tags",
            Levelling.Applied(0.0) to "ReplayGain tags read; volume left unchanged",
            Levelling.Applied(-4.2, GainSource.ANALYSED) to "Analysed loudness: volume levelled by -4.2 dB",
            Levelling.Applied(0.04, GainSource.ANALYSED) to "Loudness analysed; volume left unchanged",
            Levelling.Untagged to "No ReplayGain tags or loudness analysis yet, so this track plays at its own level",
            Levelling.Off to "Volume levelling is off",
        )
        for ((levelling, line) in expected) {
            now.value = now.value.copy(levelling = levelling)
            assertEquals(line, presenter.state.value.signalPath.levelling)
        }
    }

    @Test
    fun togglePlayPauseCallsTheTransportLambda() = runTest(UnconfinedTestDispatcher()) {
        var calls = 0
        val presenter = nowPlayingPresenter(togglePlayPauseAction = { calls += 1 })
        presenter.togglePlayPause()
        assertEquals(1, calls)
    }

    private fun TestScope.nowPlayingPresenter(
        nowPlaying: StateFlow<NowPlayingState> = MutableStateFlow(NowPlayingState()),
        queue: StateFlow<PlaybackQueue> = MutableStateFlow(PlaybackQueue()),
        volume: StateFlow<Float> = MutableStateFlow(1f),
        settings: StateFlow<AppSettings> = MutableStateFlow(AppSettings()),
        spotifyState: StateFlow<ProviderState> = MutableStateFlow(ProviderState.AVAILABLE),
        sleepTimer: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState()),
        downloads: StateFlow<Map<String, DownloadItemState>> = MutableStateFlow(emptyMap()),
        togglePlayPauseAction: () -> Unit = {},
        scope: CoroutineScope = backgroundScope,
    ) = NowPlayingPresenter(
        nowPlaying = nowPlaying,
        queue = queue,
        volume = volume,
        settings = settings,
        spotifyState = spotifyState,
        sleepTimer = sleepTimer,
        downloads = downloads,
        explicitSpotifyDevice = false,
        availabilityFor = { _, _ ->
            TrackAvailabilityInfo(
                status = TrackAvailability.UNAVAILABLE,
                label = "Unavailable",
                playbackSource = PlaybackSourceKind.UNKNOWN,
                playbackSourceLabel = "Unknown",
            )
        },
        togglePlayPauseAction = togglePlayPauseAction,
        skipPrevious = {},
        skipNext = {},
        seekToPosition = {},
        cycleRepeatAction = {},
        toggleShuffleAction = {},
        canSkipNextAction = { false },
        toggleFavoriteTrack = { false },
        setFavoriteFlag = { _, _ -> },
        setVolumeLive = {},
        setPlaybackVolumeAction = {},
        retry = {},
        tryAnother = {},
        startSleepDurationAction = {},
        startSleepEndOfTrackAction = {},
        cancelSleepAction = {},
        scope = scope,
    )

    @Test
    fun qualityClassPicksBadgeColour() {
        assertEquals(QualityClass.Cd, qualityClass(AudioQuality(QualityTier.LOSSLESS, sampleRateHz = 44_100, bitDepth = 16)))
        assertEquals(QualityClass.HiRes, qualityClass(AudioQuality(QualityTier.LOSSLESS, sampleRateHz = 96_000, bitDepth = 24)))
        assertEquals(QualityClass.HiRes, qualityClass(AudioQuality(QualityTier.HI_RES)))
        assertEquals(QualityClass.Lossy, qualityClass(AudioQuality(QualityTier.HIGH, bitrateKbps = 320)))
        assertEquals(null, qualityClass(null))
    }
}
