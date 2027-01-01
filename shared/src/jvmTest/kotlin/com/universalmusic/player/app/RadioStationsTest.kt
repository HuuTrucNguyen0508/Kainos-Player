package com.universalmusic.player.app

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.Listen
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.history.PlayHistory
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.AudioQuality
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import com.universalmusic.player.domain.playback.DefaultSourceResolver
import com.universalmusic.player.domain.playback.EngineState
import com.universalmusic.player.domain.playback.EngineStatus
import com.universalmusic.player.domain.playback.PlaybackEngine
import com.universalmusic.player.domain.playback.PlayerSession
import com.universalmusic.player.domain.radio.RadioCandidate
import com.universalmusic.player.domain.radio.RadioDials
import com.universalmusic.player.domain.radio.RadioDistance
import com.universalmusic.player.domain.radio.RadioLane
import com.universalmusic.player.domain.radio.RadioLibrary
import com.universalmusic.player.domain.radio.RadioSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RadioStationsTest {
    @Test
    fun aStationPlaysItsFirstSeedAndGoesOnWithSongsFromAnySource() = runTest {
        val rig = Rig(this)
        assertTrue(rig.stations.start(listOf(song("seed", "local:"), song("other")), "Album"))
        runCurrent()
        assertEquals("seed", rig.player.nowPlaying.value.track?.title)
        assertEquals("Album", rig.player.station.value?.title)
        assertEquals(listOf("local:seed", "yt:other"), rig.player.station.value?.seeds?.map { it.canonicalId })
        assertEquals(3, rig.player.queueState.value.upcoming.size)
        assertFalse(rig.stations.start(listOf(song("gone").copy(sources = emptyList())), null))
    }

    @Test
    fun aNewDialReplacesTheUnheardSongsAndKeepsTheOnePlaying() = runTest {
        val rig = Rig(this)
        rig.stations.start(listOf(song("seed")), null)
        runCurrent()
        val before = rig.player.queueState.value.upcoming.map { it.id }
        rig.stations.setDials(RadioDials(distance = RadioDistance.FAR))
        runCurrent()
        val after = rig.player.queueState.value
        assertEquals(RadioDistance.FAR, rig.player.station.value?.dials?.distance)
        assertEquals("seed", after.current?.track?.title)
        assertEquals(3, after.upcoming.size)
        assertTrue(after.upcoming.none { it.id in before })
    }

    @Test
    fun reactionsReachTheStationOnlyWhileItContinuesTheQueue() = runTest {
        val rig = Rig(this)
        rig.stations.start(listOf(song("seed")), null)
        runCurrent()
        val pick = rig.player.queueState.value.upcoming.first().track
        rig.stations.onHeartTapped(pick)
        runCurrent()
        assertEquals(listOf(pick.canonicalId), rig.player.station.value?.steering?.liked?.map { it.canonicalId })

        rig.stations.onListenEnded(PlayEvent(pick, 0, 200_000, completed = true, EndReason.FINISHED))
        runCurrent()
        val taught = rig.player.station.value?.steering?.pathWeights
        assertTrue(taught!!.values.all { it > 1 })

        rig.player.play(listOf(song("else")))
        runCurrent()
        rig.stations.setDials(RadioDials(distance = RadioDistance.CLOSE))
        rig.stations.onHeartTapped(song("else"))
        runCurrent()
        assertNull(rig.player.station.value)
        assertEquals(listOf("else"), rig.player.queueState.value.items.map { it.track.title })
    }

    @Test
    fun aStationThatNeverFindsASongSaysSoAndOneThatRunsOutDoesNot() = runTest {
        fun said(picks: Int): List<String> {
            val rig = Rig(this) { if (it.title == "seed") picks else 0 }
            val titles = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { rig.stations.nothingFound.toList(titles) }
            rig.stations.start(listOf(song("seed")), null)
            runCurrent()
            assertEquals(picks, rig.player.queueState.value.upcoming.size)
            // The station is asked again only once a song has moved on.
            if (picks > 0) rig.player.skipToNext()
            runCurrent()
            assertNull(rig.player.station.value)
            return titles
        }
        assertEquals(listOf("seed"), said(picks = 0))
        assertEquals(emptyList(), said(picks = 2))
    }

    @Test
    fun aLaneWithoutAnAccountHasNothingRatherThanFailing() = runTest {
        val offline = object : RadioSource {
            override val lane = RadioLane.SPOTIFY
            override suspend fun similarTo(seed: Track): List<RadioCandidate> = error("not signed in")
        }
        assertEquals(emptyList(), AccountRadioSource(offline) { false }.similarTo(song("seed")))
        assertNull(AccountTrackFinder({ error("not signed in") }) { false }.find(RadioCandidate("a", listOf("b"))))
    }

    @Test
    fun theLibraryViewIsRebuiltOnlyWhenAPartChanges() = runTest {
        var liked = listOf(song("liked", "spotify:"))
        val file = song("file", "local:")
        val files = listOf(file)
        val none = emptySet<String>()
        var reads = 0
        val log = ListenLog(
            listOf(Listen("yt:heard", 0, 200_000, true), Listen("yt:skipped", 0, 2_000, false), Listen("local:file", 0, 200_000, true)),
            listOf(song("heard"), song("skipped"), file),
        )
        val view = RadioLibraryView(
            local = { files }, remembered = { files }, spotifyLiked = { liked }, favorites = { none },
            history = { PlayHistory.EMPTY }, listens = { reads++; log }, analyses = { none },
            isrcOf = { if (it.canonicalId == "local:file") "GBAAA8400001" else null }, featuresOf = { null },
        )
        val first = view.read()
        assertEquals(listOf("GBAAA8400001"), first.local.map { it.isrc })
        assertEquals(listOf("spotify:liked", "yt:heard"), first.known.map { it.canonicalId })
        assertSame(first, view.read())
        assertEquals(1, reads)
        liked = emptyList()
        assertNotSame(first, view.read())
    }

    @Test
    fun onlyQuickExplicitSkipsCarryAcrossProvidersAndKeepTheirOwnTimestamp() = runTest {
        val log = ListenLog(
            listOf(
                Listen("yt:skipped", 1_000, 2_000, false, EndReason.SKIPPED),
                Listen("yt:skipped", 5_000, 29_999, false, EndReason.SKIPPED),
                Listen("yt:skipped", 40_000, 1_000, false, EndReason.FAILED),
                Listen("yt:failure", 50_000, 2_000, false, EndReason.FAILED),
                Listen("yt:unknown", 60_000, 2_000, false),
                Listen("yt:replaced", 70_000, 2_000, false, EndReason.REPLACED),
                Listen("yt:long", 80_000, 30_000, false, EndReason.SKIPPED),
            ),
            listOf(song("skipped"), song("failure"), song("unknown"), song("replaced"), song("long"), song("unplayed")),
        )
        val view = RadioLibraryView(
            local = { emptyList() }, remembered = { emptyList() }, spotifyLiked = { emptyList() }, favorites = { emptySet() },
            history = { PlayHistory.EMPTY }, listens = { log }, analyses = { Unit },
            isrcOf = { null }, featuresOf = { null },
        )
        val library = view.read()
        assertEquals(listOf("yt:long"), library.known.map { it.canonicalId })
        val skip = library.quickSkips.single()
        assertEquals("skipped", skip.recording.title)
        assertTrue(skip.recording.fromYouTube)
        assertEquals(5_000, skip.startedAtMs)
    }

    private class Rig(scope: TestScope, picks: (Track) -> Int = { 30 }) {
        val player: PlayerSession = PlayerSession(SilentEngine(), DefaultSourceResolver(), scope.backgroundScope, clock = { 0 })
        val stations = RadioStations(
            online = listOf(object : RadioSource {
                override val lane = RadioLane.YOUTUBE
                override suspend fun similarTo(seed: Track) = (1..picks(seed)).map { n ->
                    song("Pick $n of ${seed.title}").let { RadioCandidate(it.title, listOf(it.artists.first().name), it.durationMs, track = it) }
                }
            }),
            finders = emptyList(),
            library = { RadioLibrary.EMPTY },
            forcedProvider = { null },
            clock = { 1_000 },
            player = { player },
        )
    }
}

private fun song(title: String, prefix: String = "yt:"): Track {
    val provider = when (prefix) {
        "local:" -> ProviderId.LOCAL
        "spotify:" -> ProviderId.SPOTIFY
        else -> ProviderId.YOUTUBE_MUSIC
    }
    return Track(
        canonicalId = "$prefix$title", title = title, artists = listOf(ArtistRef("artist:$title", "Artist of $title")),
        durationMs = 200_000,
        sources = listOf(PlaybackSource(provider, title, isPlayable = true, handle = PlaybackHandle.Url("file:///$title"))),
    )
}

private class SilentEngine : PlaybackEngine {
    override val state = MutableStateFlow(EngineState())
    override suspend fun play(handle: PlaybackHandle, quality: AudioQuality?, playGeneration: Long) {
        state.value = EngineState(EngineStatus.PLAYING, durationMs = 200_000, playGeneration = playGeneration)
    }
    override fun pause() { state.value = state.value.copy(status = EngineStatus.PAUSED) }
    override fun resume() { state.value = state.value.copy(status = EngineStatus.PLAYING) }
    override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun stop() { state.value = state.value.copy(status = EngineStatus.IDLE) }
    override fun setVolume(volume: Float) = Unit
}
