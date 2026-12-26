package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.history.EndReason
import com.universalmusic.player.data.history.PlayEvent
import com.universalmusic.player.data.library.toPersisted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StationMemoryTest {
    private val songs = (1..8).map { song("spotify:$it", "Title $it", "Artist $it") }
    private val youtube = RadioPath(RadioLane.YOUTUBE, "seed-a")
    private val deezer = RadioPath(RadioLane.DEEZER, "seed-b")

    private fun chosen(index: Int, vararg paths: RadioPath = arrayOf(youtube)) =
        ChosenSong(songs[index], setOf(songs[index].identify().key), RadioReason(paths.toList(), "Seed"))

    private fun StationMemory.handOver(vararg chosen: ChosenSong, queued: Set<String> = emptySet()) =
        assertTrue(commit(begin(queued), chosen.toList()))

    private fun StationMemory.weight(path: RadioPath) = current.steering.pathWeights[path.key] ?: 1.0

    @Test
    fun aReactionMovesEveryRouteBehindTheSongAndNoOther() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0, youtube, deezer), chosen(1, youtube))
        memory.steer(skipped(songs[0]))
        // One song suggested by two lanes for two seeds: each pair is judged by its own key.
        assertEquals(setOf(youtube.key, deezer.key), memory.current.steering.pathWeights.keys)
        assertEquals(0.72 + 0.28 * 0.05, memory.weight(deezer), 1e-9)
        memory.steer(finished(songs[1]))
        assertTrue(memory.weight(youtube) > memory.weight(deezer))
        assertFalse(RadioPath(RadioLane.YOUTUBE, "seed-b").key in memory.current.steering.pathWeights)
    }

    @Test
    fun weightsStayWithinTheirLimitsAndDriftBack() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0), chosen(1, deezer), chosen(2, RadioPath(RadioLane.SPOTIFY, "x")))
        repeat(30) { memory.steer(skipped(songs[0])) }
        assertTrue(memory.weight(youtube) in 0.25..0.35)
        repeat(8) { memory.heart(songs[1].copy(canonicalId = songs[1].canonicalId).toPersisted(NOW)) }
        assertEquals(1.25, memory.weight(deezer), 1e-9)
        repeat(100) { memory.steer(finished(songs[2])) }
        assertEquals(1.0, memory.weight(youtube), 0.01)
        assertTrue(memory.weight(RadioPath(RadioLane.SPOTIFY, "x")) <= 1.6)
    }

    @Test
    fun onlyAFinishOrAnExplicitSkipSteers() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0))
        for (reason in listOf(EndReason.FAILED, EndReason.STOPPED, EndReason.REPLACED, EndReason.WENT_BACK, EndReason.UNKNOWN)) {
            assertFalse(memory.steer(PlayEvent(songs[0], NOW, 5_000, completed = false, reason)))
        }
        assertFalse(memory.steer(skipped(songs[0], afterMs = 90_000)))
        assertFalse(memory.steer(skipped(song("spotify:own", "Queued By Hand", "Me"))))
        assertEquals(emptyMap(), memory.current.steering.pathWeights)
    }

    @Test
    fun songsTheSessionTakesBackMayBeChosenAgainEvenAfterARestart() {
        val before = StationMemory(stationOf(seedSong))
        before.handOver(chosen(0), chosen(1))
        val restored = StationMemory(before.current)
        restored.takenBack(listOf(songs[0]))
        assertEquals(setOf(songs[1].canonicalId), restored.current.reasons.keys)
        assertEquals(listOf(songs[1].identify().key), restored.current.played)
    }

    @Test
    fun twoQuickSkipsInARowAskForARefresh() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0), chosen(1), chosen(2), chosen(3), chosen(4))
        assertFalse(memory.steer(skipped(songs[0])))
        assertFalse(memory.steer(finished(songs[1])))
        assertFalse(memory.steer(skipped(songs[2])))
        assertTrue(memory.steer(skipped(songs[3])))
        assertFalse(memory.steer(skipped(songs[4])), "the count starts again after a refresh")
    }

    @Test
    fun aQuickSkipHalvesTheArtistForEightSongs() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0))
        memory.steer(skipped(songs[0]))
        val artist = songs[0].identify().lead!!
        assertEquals(0.5, memory.begin(setOf("x")).chance(artist))
        (1..7).forEach { memory.handOver(chosen(it)) }
        assertEquals(0.5, memory.begin(emptySet()).chance(artist))
        memory.handOver(ChosenSong(song("spotify:9", "Title 9", "Artist 9"), setOf("nine"), RadioReason(listOf(youtube), "Seed")))
        assertEquals(1.0, memory.begin(emptySet()).chance(artist))
    }

    @Test
    fun aHeartAddsTheSongAsASeedOnce() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(*(0..6).map { chosen(it) }.toTypedArray())
        memory.heart(song("spotify:else", "Not Ours", "X").toPersisted(NOW))
        assertEquals(emptyList(), memory.current.steering.liked)
        (0..6).forEach { memory.heart(songs[it].toPersisted(NOW)) }
        memory.heart(songs[6].toPersisted(NOW))
        assertEquals(songs.subList(2, 7).map { it.canonicalId }, memory.current.steering.liked.map { it.canonicalId })
    }

    @Test
    fun anOvertakenBatchWritesNothingDown() {
        val memory = StationMemory(stationOf(seedSong))
        val old = memory.begin(emptySet())
        memory.setDials(RadioDials(RadioFamiliarity.NEW))
        assertFalse(memory.commit(old, listOf(chosen(0))))
        assertEquals(RadioFamiliarity.NEW, memory.current.dials.familiarity)
        assertEquals(emptyList(), memory.current.played)

        val slow = memory.begin(emptySet())
        val newer = memory.begin(emptySet())
        assertFalse(memory.commit(slow, listOf(chosen(0))))
        assertTrue(memory.commit(newer, listOf(chosen(1))))
    }

    @Test
    fun aReactionDuringABatchSurvivesItsCommit() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0))
        val running = memory.begin(setOf(songs[0].canonicalId))
        memory.steer(skipped(songs[0]))
        assertTrue(memory.commit(running, listOf(chosen(1))))
        assertTrue(memory.weight(youtube) < 1)
        assertEquals(2, memory.current.played.size)
    }

    @Test
    fun aRefreshGivesBackUnheardSongsButNotHeardOnes() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0), chosen(1), chosen(2))
        memory.steer(finished(songs[0]))
        memory.setDials(RadioDials(distance = RadioDistance.FAR))
        // The session dropped the two unheard songs, and the listener cleared the history.
        memory.begin(emptySet())
        assertEquals(listOf(songs[0].identify().key), memory.current.played)
        assertEquals(setOf(songs[0].canonicalId), memory.current.reasons.keys)
    }

    @Test
    fun aSongTheListenerRemovedStaysAway() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0), chosen(1), chosen(2))
        memory.steer(finished(songs[0]))
        memory.steer(finished(songs[1]))
        memory.begin(setOf(songs[0].canonicalId, songs[1].canonicalId))
        assertEquals(3, memory.current.played.size)
    }

    @Test
    fun aBatchTheSessionNeverQueuedIsGivenBack() {
        val memory = StationMemory(stationOf(seedSong))
        memory.handOver(chosen(0), chosen(1))
        memory.begin(setOf(seedSong.canonicalId))
        assertEquals(emptyList(), memory.current.played)
    }

    @Test
    fun theSpecKeepsOnlyTheNewestReasonsAndPlayedSongs() {
        val memory = StationMemory(stationOf(seedSong))
        val queued = HashSet<String>()
        repeat(RadioSpec.MAX_PLAYED + 20) { index ->
            val track = song("spotify:n$index", "N $index", "Artist $index")
            memory.handOver(ChosenSong(track, setOf("key $index"), RadioReason(listOf(youtube), "Seed")), queued = queued)
            queued += track.canonicalId
        }
        assertEquals(RadioSpec.MAX_REASONS, memory.current.reasons.size)
        assertEquals("spotify:n519", memory.current.reasons.keys.last())
        assertEquals(RadioSpec.MAX_PLAYED, memory.current.played.size)
        assertEquals("key 519", memory.current.played.last())
    }
}
