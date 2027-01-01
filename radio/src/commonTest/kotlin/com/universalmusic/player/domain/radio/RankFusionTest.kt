package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RankFusionTest {
    private val seed = original(seedSong)

    private fun original(track: Track, role: SeedRole = SeedRole.ORIGINAL) =
        StationSeed(track, track.identify(), role)

    private fun List<RadioCandidate>.read() = map { Suggestion(it, it.identify()!!) }

    private fun fuse(
        vararg answers: Pair<RadioLane, List<RadioCandidate>>,
        tuning: DistanceTuning = DistanceTuning.BALANCED,
        steering: Map<String, Double> = emptyMap(),
        widen: Int = 1,
    ) = RankFusion(tuning, steering).fuse(listOf(seed), answers.associate { (lane, songs) -> RadioPath(lane, seed.id) to songs.read() }, widen)

    @Test
    fun aSongTwoLanesSuggestIsJoinedAndRanksFirst() {
        val songs = fuse(
            RadioLane.YOUTUBE to listOf(suggested("First", "A"), suggested("Shared (Official Video)", "B")),
            RadioLane.LISTENBRAINZ to listOf(suggested("Other", "C"), suggested("Shared", "B", durationMs = null)),
        )
        assertEquals("Shared", songs.first().candidate.title.take(6))
        assertEquals(setOf(RadioLane.YOUTUBE, RadioLane.LISTENBRAINZ), songs.first().shares.keys.map { it.lane }.toSet())
        assertEquals(3, songs.size)
    }

    @Test
    fun oneNameWithConflictingLengthsIsTwoSongs() {
        val songs = fuse(
            RadioLane.YOUTUBE to listOf(suggested("Song", "A", 300_000)),
            RadioLane.DEEZER to listOf(suggested("Song", "A", 200_000)),
            RadioLane.LISTENBRAINZ to listOf(suggested("Song", "A", null)),
        )
        assertEquals(listOf(200_000L, 300_000L), songs.map { it.candidate.durationMs!! }.sorted())
    }

    @Test
    fun anIsrcJoinsWhatTwoServicesSpellDifferently() {
        val songs = fuse(
            RadioLane.YOUTUBE to listOf(suggested("夜", "A", isrc = "JPAB01234567")),
            RadioLane.DEEZER to listOf(suggested("Yoru", "A", isrc = "JP-AB0-12-34567")),
        )
        assertEquals(1, songs.size)
    }

    @Test
    fun aReusedIsrcStillJoinsAlternateCreditsWithinEachVersion() {
        val code = "JPAB01234567"
        val songs = fuse(
            RadioLane.SPOTIFY to listOf(suggested("Yoru (Nightcore)", "A", isrc = code)),
            RadioLane.YOUTUBE to listOf(suggested("夜", "A", isrc = code)),
            RadioLane.DEEZER to listOf(suggested("Yoru", "B", isrc = code)),
        )
        assertEquals(2, songs.size)
        val studio = songs.single { it.shares.size == 2 }
        assertEquals(setOf(RadioLane.YOUTUBE, RadioLane.DEEZER), studio.shares.keys.map { it.lane }.toSet())
    }

    @Test
    fun theFurtherSongsOfOneArtistCountLess() {
        val songs = fuse(RadioLane.YOUTUBE to (1..3).map { suggested("Same $it", "One") } + suggested("Else", "Two"))
        assertEquals("Else", songs[1].candidate.title)
    }

    @Test
    fun deezerRepeatsTheSeedsOwnArtistAtMostTwice() {
        val answer = (1..6).map { suggested("Own $it", "Seed Artist") } + suggestions("other", 4)
        fun own(tuning: DistanceTuning) = fuse(RadioLane.DEEZER to answer, tuning = tuning).count { it.candidate.title.startsWith("Own") }
        assertEquals(2, own(DistanceTuning.BALANCED))
        assertEquals(1, own(DistanceTuning.FAR))
    }

    @Test
    fun aShortDeezerRadioOfOneArtistCountsOnlyWhenNobodyElseAnswered() {
        val short = (1..3).map { suggested("Own $it", "Seed Artist") }
        assertEquals(3, fuse(RadioLane.DEEZER to short).size)
        val beside = fuse(RadioLane.DEEZER to short, RadioLane.YOUTUBE to suggestions("yt", 2))
        assertTrue(beside.none { it.candidate.title.startsWith("Own") })
    }

    @Test
    fun soundCarriesTheStationWhenNoServiceKnowsTheSeed() {
        val alone = fuse(RadioLane.SOUND to suggestions("s", 1)).single().score
        val beside = fuse(RadioLane.SOUND to suggestions("s", 1), RadioLane.YOUTUBE to suggestions("yt", 1))
            .single { it.candidate.title.startsWith("s ") }.score
        assertEquals(0.6, beside / alone, 1e-9)
    }

    @Test
    fun depthLimitsAListUntilItIsWidened() {
        val answer = suggestions("yt", 50)
        assertEquals(15, fuse(RadioLane.YOUTUBE to answer, tuning = DistanceTuning.CLOSE).size)
        assertEquals(30, fuse(RadioLane.YOUTUBE to answer, tuning = DistanceTuning.CLOSE, widen = 2).size)
    }

    @Test
    fun aNightcoreSeedPrefersVersionsLikeIt() {
        val nightcore = original(song("local:n", "Lantern (Nightcore)", "Uploader"))
        val answer = listOf(suggested("Plain", "A"), suggested("Fast (Sped Up)", "B")).read()
        val songs = RankFusion(DistanceTuning.BALANCED, emptyMap()).fuse(listOf(nightcore), mapOf(RadioPath(RadioLane.YOUTUBE, nightcore.id) to answer))
        assertEquals("Fast (Sped Up)", songs.first().candidate.title)
    }

    @Test
    fun originalsKeepSixtyPercentHoweverSteeringMovedTheWeights() {
        val roles = listOf(SeedRole.ORIGINAL, SeedRole.LIKED, SeedRole.LIKED)
        // The original's lanes sank to the floor and the hearted songs' rose to the ceiling.
        for (weights in listOf(listOf(1.0, 1.0, 1.0), listOf(0.25, 1.6, 1.6), listOf(5.0, 0.3, 0.3))) {
            val shares = balanceSeeds(roles, weights).zip(weights) { factor, weight -> factor * weight }
            assertTrue(shares[0] / shares.sum() >= 0.6 - 1e-9, "$weights gave $shares")
        }
    }

    @Test
    fun aPassingSeedStaysUnderAQuarter() {
        val roles = listOf(SeedRole.ORIGINAL, SeedRole.LIKED, SeedRole.PASSING)
        for (weights in listOf(listOf(1.0, 1.0, 1.0), listOf(1.0, 0.0, 5.0), listOf(0.0, 1.0, 5.0))) {
            val shares = balanceSeeds(roles, weights).zip(weights) { factor, weight -> factor * weight }
            assertTrue(shares[2] / shares.sum() <= 0.25 + 1e-9, "$weights gave $shares")
        }
    }

    @Test
    fun originalsKeepTheirShareOfTheFusedScoresAfterSteering() {
        val liked = original(song("spotify:liked", "Liked", "Liked Artist"), SeedRole.LIKED)
        val steering = mapOf("YOUTUBE|${seed.id}" to 0.25, "YOUTUBE|${liked.id}" to 1.6)
        val songs = RankFusion(DistanceTuning.BALANCED, steering).fuse(
            listOf(seed, liked),
            mapOf(RadioPath(RadioLane.YOUTUBE, seed.id) to suggestions("mine", 30).read(), RadioPath(RadioLane.YOUTUBE, liked.id) to suggestions("theirs", 30).read()),
        )
        assertEquals(0.6, songs.filter { it.candidate.title.startsWith("mine") }.sumOf { it.score } / songs.sumOf { it.score }, 1e-6)
    }
}
