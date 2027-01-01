package com.universalmusic.player.domain.radio

import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UniversalRadioTest {
    private fun lane(lane: RadioLane, vararg songs: RadioCandidate) = Lane(lane) { songs.toList() }
    private val offline = Lane(RadioLane.YOUTUBE) { error("offline") }

    private suspend fun assertRetries(radio: UniversalRadio) {
        assertFailsWith<StationUnavailableException> { radio.nextBatch(queueOf(seedSong)) }
    }

    // --- Finished or later ---------------------------------------------------------------------

    @Test
    fun everyLaneAnsweringNothingFinishesTheStation() = runTest {
        val radio = radio(sources = listOf(lane(RadioLane.YOUTUBE), lane(RadioLane.DEEZER)))
        assertEquals(emptyList(), radio.nextBatch(queueOf(seedSong)))
    }

    @Test
    fun anEmptyBatchWithAFailedLaneIsAskedAgain() = runTest {
        assertRetries(radio(sources = listOf(offline, lane(RadioLane.DEEZER))))
    }

    @Test
    fun oneFailingLaneNeverFailsABatch() = runTest {
        val radio = radio(sources = listOf(offline, Lane(RadioLane.DEEZER) { suggestions("d", 10) }))
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
    }

    @Test
    fun aBrokenAnalysisCostsOnlyItsOwnLane() = runTest {
        val broken = RadioLibrary(listOf(song("local:1", "File", "A")), emptyList(), emptySet(), emptyMap()) { error("corrupt row") }
        val radio = radio(sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 10) }, SoundSource { broken }), library = broken)
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
    }

    @Test
    fun anEmptyBatchWithATimedOutLaneIsAskedAgain() = runTest {
        assertRetries(radio(sources = listOf(Lane(RadioLane.YOUTUBE) { awaitCancellation() }, lane(RadioLane.DEEZER))))
        assertEquals(8_000, currentTime)
    }

    @Test
    fun aTimeoutInsideALaneIsThatLanesFailureAndNotACancellation() = runTest {
        val impatient = Lane(RadioLane.YOUTUBE) { withTimeout(10) { awaitCancellation() } }
        assertRetries(radio(sources = listOf(impatient)))
    }

    @Test
    fun aLaneThatFailedIsAskedAgainAndOneThatAnsweredIsNot() = runTest {
        var up = false
        val flaky = Lane(RadioLane.YOUTUBE) { if (up) suggestions("yt", 40) else error("offline") }
        val steady = Lane(RadioLane.DEEZER) { suggestions("d", 40) }
        val radio = radio(sources = listOf(flaky, steady))
        val first = radio.nextBatch(queueOf(seedSong))
        up = true
        val second = radio.nextBatch(queueOf(listOf(seedSong) + first))
        radio.nextBatch(queueOf(listOf(seedSong) + first + second))
        assertEquals(2, flaky.asked.size)
        assertEquals(1, steady.asked.size)
    }

    @Test
    fun aDefiniteMissFinishesButAFailedLookupDoesNot() = runTest {
        val sources = listOf(lane(RadioLane.YOUTUBE, *suggestions("yt", 3).toTypedArray()))
        val nowhere = Shop { false }
        assertEquals(emptyList(), radio(sources = sources, finders = listOf(nowhere)).nextBatch(queueOf(seedSong)))
        assertRetries(radio(sources = sources, finders = listOf(nowhere, RadioTrackFinder { error("rate limited") })))
    }

    @Test
    fun songsNobodyHasDoNotHideTheDeeperOnes() = runTest {
        val shop = Shop { !it.title.startsWith("rare") }
        val lane = Lane(RadioLane.YOUTUBE) { suggestions("rare", 30) + suggestions("common", 20) }
        val radio = radio(sources = listOf(lane), finders = listOf(shop))
        // Twelve requests a batch: the first two only learn what is missing.
        repeat(2) { assertRetries(radio) }
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
    }

    @Test
    fun aDialThatLeavesNothingKeepsTheStationForAnotherSetting() = runTest {
        val radio = radio(stationOf(seedSong, dials = RadioDials(RadioFamiliarity.MINE)), listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 10) }))
        assertRetries(radio)
        assertTrue(radio.station.dry)
        radio.setDials(RadioDials())
        assertFalse(radio.station.dry)
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
    }

    @Test
    fun aRestoredStationGoesOnFromTheSongItLastFinished() = runTest {
        val heard = song("spotify:heard", "Heard", "Somebody")
        val lane = Lane(RadioLane.YOUTUBE) { if (it.canonicalId == heard.canonicalId) suggestions("next", 10) else listOf(suggested("Heard", "Somebody", track = heard)) }
        val before = radio(sources = listOf(lane))
        assertEquals(listOf(heard.canonicalId), before.nextBatch(queueOf(seedSong)).map { it.canonicalId })
        before.steer(finished(heard))

        val after = radio(before.station, sources = listOf(lane))
        assertEquals(3, after.nextBatch(queueOf(song("local:mine", "Mine", "Me"))).size)
    }

    @Test
    fun aMissIsRememberedAndAFailureIsNot() = runTest {
        var down = true
        val misses = Shop { it.title != "yt song 1" }
        val radio = radio(
            sources = listOf(Lane(RadioLane.YOUTUBE) { listOf(suggested("yt song 1", "a")) }),
            finders = listOf(misses, RadioTrackFinder { if (down) error("offline") else null }),
        )
        assertRetries(radio)
        down = false
        assertEquals(emptyList(), radio.nextBatch(queueOf(seedSong)))
        assertEquals(1, misses.calls)
    }

    @Test
    fun cancellingABatchEndsItAndKeepsWhatWasAskedForTheNext() = runTest {
        val slow = Lane(RadioLane.YOUTUBE) { delay(2_000); suggestions("yt", 10) }
        val radio = radio(sources = listOf(slow))
        val batch = launch { radio.nextBatch(queueOf(seedSong)) }
        runCurrent()
        batch.cancelAndJoin()
        assertTrue(batch.isCancelled)
        assertEquals(0, currentTime)
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(1, slow.asked.size)
        assertEquals(2_000, currentTime)
    }

    // --- Budgets -------------------------------------------------------------------------------

    @Test
    fun aHungLaneHoldsTheBatchNoLongerThanItsDeadline() = runTest {
        // Blocking code does not notice a cancellation, which is what NonCancellable stands for.
        val hung = Lane(RadioLane.LISTENBRAINZ) { withContext(NonCancellable) { delay(60_000) }; emptyList() }
        val radio = radio(sources = listOf(hung, Lane(RadioLane.YOUTUBE) { suggestions("yt", 10) }))
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(8_000, currentTime)
    }

    @Test
    fun enoughSuggestionsEndTheWaitAndTheLateAnswerCountsForTheNextBatch() = runTest {
        val late = Lane(RadioLane.LISTENBRAINZ) { delay(6_000); suggestions("late", 40) }
        val quick = Lane(RadioLane.YOUTUBE) { delay(500); suggestions("yt", 20) }
        val radio = radio(sources = listOf(late, quick))
        val first = radio.nextBatch(queueOf(seedSong))
        assertEquals(3, first.size)
        assertEquals(2_000, currentTime)
        delay(10_000)
        val second = radio.nextBatch(queueOf(listOf(seedSong) + first))
        assertEquals(12_000, currentTime)
        assertEquals(1, late.asked.size)
        assertTrue((first + second).any { it.title.startsWith("late") })
    }

    @Test
    fun aSeedWithLittleToOfferGoesOnFromTheSongsItLedTo() = runTest {
        val lane = Lane(RadioLane.YOUTUBE) { if (it.canonicalId == seedSong.canonicalId) suggestions("near", 3) else suggestions("on from ${it.title}", 10) }
        val radio = radio(sources = listOf(lane))
        var queue = listOf(seedSong)
        repeat(4) { queue = queue + radio.nextBatch(queueOf(queue)) }
        assertEquals(13, queue.size)
        assertTrue(queue.any { it.title.startsWith("on from near song") })
    }

    @Test
    fun aBatchAsksAtMostTwelveTimesForCopies() = runTest {
        val nowhere = Shop { false }
        val radio = radio(sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 30) }), finders = listOf(nowhere))
        assertRetries(radio)
        assertEquals(12, nowhere.calls)
        // What was not there is known now, so the next batch gets further.
        assertRetries(radio)
        assertEquals(24, nowhere.calls)
        assertEquals(emptyList(), radio.nextBatch(queueOf(seedSong)))
        assertEquals(30, nowhere.calls)
    }

    @Test
    fun aBatchOutOfRequestsReturnsTheSongsItHas() = runTest {
        var calls = 0
        val rare = Shop { ++calls == 5 }
        val radio = radio(sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 30) }), finders = listOf(rare))
        assertEquals(1, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(12, rare.calls)
    }

    @Test
    fun lookingForCopiesStopsAfterTenSecondsWithWhatThereIs() = runTest {
        val slow = Shop { delay(4_000); true }
        val radio = radio(sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 30) }), finders = listOf(slow), clock = { NOW + currentTime })
        assertEquals(2, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(10_000, currentTime)
    }

    @Test
    fun outOfTimeASongThatNeedsNoLookupStillPlays() = runTest {
        val own = song("local:own", "Own", "Seed Artist")
        val sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 5) }, LibrarySource { libraryOf(listOf(own)) })
        val radio = radio(sources = sources, finders = listOf(RadioTrackFinder { awaitCancellation() }), library = libraryOf(listOf(own)), clock = { NOW + currentTime })
        assertEquals(listOf("local:own"), radio.nextBatch(queueOf(seedSong)).map { it.canonicalId })
        assertEquals(10_000, currentTime)
    }

    @Test
    fun spotifySeedsTakeTurns() = runTest {
        var running = 0
        var most = 0
        val spotify = Lane(RadioLane.SPOTIFY) {
            most = maxOf(most, ++running)
            delay(100)
            running--
            suggestions(it.title, 10)
        }
        radio(stationOf(seedSong, song("spotify:two", "Two", "B")), listOf(spotify)).nextBatch(queueOf(seedSong))
        assertEquals(2, spotify.asked.size)
        assertEquals(1, most)
    }

    // --- Copies --------------------------------------------------------------------------------

    private suspend fun copyOf(
        candidate: RadioCandidate,
        library: RadioLibrary = RadioLibrary.EMPTY,
        finders: List<RadioTrackFinder> = emptyList(),
        forced: ProviderId? = null,
    ): Track? = radio(sources = listOf(lane(RadioLane.YOUTUBE, candidate)), finders = finders, library = library, forced = forced)
        .nextBatch(queueOf(seedSong)).singleOrNull()

    @Test
    fun theListenersFileBeatsEveryStreamingCopy() = runTest {
        val candidate = suggested("Song", "A", track = song("yt:1", "Song", "A"))
        val library = libraryOf(local = listOf(song("local:1", "Song", "A", LENGTH + 2_000)), known = listOf(song("spotify:1", "Song", "A")))
        val shop = Shop()
        val copy = copyOf(candidate, library, listOf(shop))!!
        assertEquals("local:1", copy.canonicalId)
        assertEquals(listOf(ProviderId.LOCAL), copy.sources.map { it.provider })
        assertEquals(0, shop.calls)
    }

    @Test
    fun aLocalStudioCopyCannotReplaceTheSuggestedNightcoreVersionWithTheSameIsrc() = runTest {
        val code = "USSM10805133"
        val nightcore = song("yt:fast", "Nightcore - Halo", "Beyoncé", isrc = code)
        val candidate = suggested(nightcore.title, "Beyoncé", isrc = code, track = nightcore)
        val studio = song("local:studio", "Halo", "Beyoncé", isrc = code)

        assertEquals("yt:fast", copyOf(candidate, libraryOf(local = listOf(studio)))?.canonicalId)
    }

    @Test
    fun aWrongVersionIsNeverSubstituted() = runTest {
        val candidate = suggested("Song", "A")
        val library = libraryOf(listOf(song("local:live", "Song (Live)", "A"), song("local:long", "Song", "A", LENGTH + 30_000), song("local:unknown", "Song", "A", null)))
        assertNull(copyOf(candidate, library))
        for (wrong in listOf(song("spotify:w", "Song (Acoustic)", "A"), song("spotify:w", "Song", "A", LENGTH + 5_000), song("spotify:w", "Song", "Cover Band"))) {
            assertNull(copyOf(candidate, finders = listOf(RadioTrackFinder { wrong })))
        }
    }

    @Test
    fun withoutALengthTheNamesDecide() = runTest {
        assertEquals("local:1", copyOf(suggested("Song", "A", null), libraryOf(listOf(song("local:1", "Song", "A"))))?.canonicalId)
    }

    @Test
    fun aYouTubeSuggestionPlaysFromSpotifyAndCarriesItsOwnCopyAsAFallback() = runTest {
        val candidate = suggested("Song", "A", track = song("yt:1", "Song", "A", streamUrl = "https://expires.example/audio"))
        val youTube = Shop("yt:")
        val copy = copyOf(candidate, finders = listOf(Shop(), youTube))!!
        assertEquals(listOf(ProviderId.SPOTIFY, ProviderId.YOUTUBE_MUSIC), copy.sources.map { it.provider })
        assertTrue(copy.sources.all { it.streamUrl == null && it.handle is PlaybackHandle.ProviderPlayback })
        assertEquals(0, youTube.calls)
        assertEquals("yt:1", copyOf(candidate, finders = listOf(Shop { false }, youTube))?.canonicalId)
        assertEquals("yt:1", copyOf(candidate, finders = listOf(RadioTrackFinder { error("429") }, youTube))?.canonicalId)
    }

    @Test
    fun aForcedProviderLimitsWhichCopiesCount() = runTest {
        val candidate = suggested("Song", "A", track = song("yt:1", "Song", "A"))
        val library = libraryOf(listOf(song("local:1", "Song", "A")))
        assertEquals("yt:1", copyOf(candidate, library, listOf(Shop(), Shop("yt:")), ProviderId.YOUTUBE_MUSIC)?.canonicalId)
        assertEquals("spotify:Song", copyOf(candidate, library, listOf(Shop(), Shop("yt:")), ProviderId.SPOTIFY)?.canonicalId)
    }

    @Test
    fun aProviderThatKeepsFailingIsLeftAloneForTheBatch() = runTest {
        var asked = 0
        val radio = radio(
            sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 30) }),
            finders = listOf(RadioTrackFinder { asked++; error("down") }, Shop("yt:")),
        )
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(2, asked)
    }

    // --- Dials ---------------------------------------------------------------------------------

    private val mineAndTheirs: RadioLibrary = libraryOf(
        local = (1..12).map { song("local:$it", "Own $it", "yt artist $it") },
        known = (13..20).map { song("spotify:own$it", "Own $it", "yt artist $it") } + song("spotify:cut", "yt song 5", "yt artist 5", LENGTH + 60_000),
    )

    private suspend fun playThrough(radio: UniversalRadio, songs: Int): List<Track> {
        val queue = mutableListOf(seedSong)
        while (queue.size <= songs) {
            val batch = radio.nextBatch(queueOf(queue, queue.lastIndex))
            if (batch.isEmpty()) break
            queue += batch
            batch.forEach { radio.steer(finished(it)) }
        }
        return queue.drop(1)
    }

    private fun mixedSources() = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 40) + suggested("Own 3", "yt artist 3") }, LibrarySource { mineAndTheirs })

    @Test
    fun mineNeverPlaysAnUnknownSongAndNewNeverAKnownOne() = runTest {
        val ownIds = (mineAndTheirs.local + mineAndTheirs.known).map { it.canonicalId }
        for (seed in 0..5) {
            val mine = radio(stationOf(seedSong, dials = RadioDials(RadioFamiliarity.MINE)), mixedSources(), library = mineAndTheirs, random = Random(seed))
            val own = playThrough(mine, 15)
            assertTrue(own.size >= 15 && own.all { it.canonicalId in ownIds }, "${own.map { it.title }}")
            assertTrue(mine.station.reasons.values.all { it.known })

            val new = radio(stationOf(seedSong, dials = RadioDials(RadioFamiliarity.NEW)), mixedSources(), library = mineAndTheirs, random = Random(seed))
            val fresh = playThrough(new, 15)
            // Another cut of a song the listener has is no discovery either.
            assertTrue(fresh.size >= 15 && fresh.none { it.title.startsWith("Own") || it.title == "yt song 5" }, "${fresh.map { it.title }}")
        }
    }

    @Test
    fun mixedIsAboutFortyPercentKnown() = runTest {
        val radio = radio(sources = mixedSources(), library = mineAndTheirs)
        assertEquals(6, playThrough(radio, 15).count { track -> radio.station.reasons.getValue(track.canonicalId).known })
    }

    @Test
    fun aDialTurnedDuringABatchWins() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slow = Lane(RadioLane.YOUTUBE) { gate.await(); suggestions("yt", 40) }
        val radio = radio(sources = listOf(slow))
        val old = async { runCatching { radio.nextBatch(queueOf(seedSong)) } }
        runCurrent()
        val dials = RadioDials(RadioFamiliarity.NEW, RadioDistance.FAR)
        radio.setDials(dials)
        gate.complete(Unit)
        assertTrue(old.await().exceptionOrNull() is StationUnavailableException)
        assertEquals(dials, radio.station.dials)
        assertEquals(emptyList(), radio.station.played)
        assertEquals(3, radio.nextBatch(queueOf(seedSong)).size)
        assertEquals(dials, radio.station.dials)
    }

    // --- Steering ------------------------------------------------------------------------------

    @Test
    fun aSongFromTwoLanesForTwoSeedsRecordsBothRoutes() = runTest {
        val other = song("spotify:two", "Second Seed", "Second Artist")
        val sources = listOf(
            Lane(RadioLane.YOUTUBE) { if (it.canonicalId == seedSong.canonicalId) listOf(suggested("Shared", "X")) else emptyList() },
            Lane(RadioLane.DEEZER) { if (it.canonicalId == other.canonicalId) listOf(suggested("Shared", "X")) else emptyList() },
        )
        val radio = radio(stationOf(seedSong, other), sources)
        val shared = radio.nextBatch(queueOf(seedSong)).single()
        val routes = listOf(RadioPath(RadioLane.YOUTUBE, seedSong.canonicalId), RadioPath(RadioLane.DEEZER, other.canonicalId))
        assertEquals(RadioReason(routes, "Seed Song", known = false), radio.station.reasons[shared.canonicalId])
        radio.steer(skipped(shared))
        assertEquals(routes.map { it.key }.toSet(), radio.station.steering.pathWeights.keys)
    }

    @Test
    fun twoQuickSkipsLetTheUnheardSongsBeChosenAgain() = runTest {
        val radio = radio(sources = listOf(Lane(RadioLane.YOUTUBE) { suggestions("yt", 6) }))
        val first = radio.nextBatch(queueOf(seedSong))
        val second = radio.nextBatch(queueOf(listOf(seedSong) + first))
        assertFalse(radio.steer(skipped(first[0])))
        assertTrue(radio.steer(skipped(first[1])))
        val heard = listOf(seedSong) + first.take(2)
        val again = radio.nextBatch(queueOf(heard, 2)) + radio.nextBatch(queueOf(heard, 2))
        assertTrue(again.map { it.title }.toSet().all { it in (first.drop(2) + second).map(Track::title) })
        assertTrue(again.isNotEmpty())
    }

    @Test
    fun aHeartedSongSeedsLaterBatches() = runTest {
        val lane = Lane(RadioLane.YOUTUBE) { suggestions(it.title, 20) }
        val radio = radio(sources = listOf(lane))
        val first = radio.nextBatch(queueOf(seedSong))
        radio.heart(first[0])
        radio.nextBatch(queueOf(listOf(seedSong) + first))
        assertEquals(listOf(seedSong.canonicalId, first[0].canonicalId), lane.asked)
    }

    // --- Seeds ---------------------------------------------------------------------------------

    @Test
    fun originalsTakeTurnsTwoAtATime() = runTest {
        val seeds = (1..3).map { song("spotify:s$it", "Seed $it", "Artist $it") }
        val lane = Lane(RadioLane.YOUTUBE) { suggestions(it.title, 40) }
        val radio = radio(stationOf(*seeds.toTypedArray()), listOf(lane))
        val first = radio.nextBatch(queueOf(seeds[0]))
        assertEquals(setOf("spotify:s1", "spotify:s2"), lane.asked.toSet())
        radio.nextBatch(queueOf(seeds.take(1) + first))
        assertEquals(setOf("spotify:s1", "spotify:s2", "spotify:s3"), lane.asked.toSet())
    }

    @Test
    fun aStationAsksAllItsSeedsBeforeItEnds() = runTest {
        val seeds = (1..5).map { song("spotify:s$it", "Seed $it", "Artist $it") }
        val lane = Lane(RadioLane.YOUTUBE) { if (it.canonicalId == "spotify:s5") suggestions("last", 5) else emptyList() }
        assertEquals(3, radio(stationOf(*seeds.toTypedArray()), listOf(lane)).nextBatch(queueOf(seeds[0])).size)
    }

    @Test
    fun theLastFinishedSongHelpsWhenSuggestionsRunShort() = runTest {
        val lane = Lane(RadioLane.YOUTUBE) { if (it.title == "Seed Song") suggestions("near", 4) else suggestions("on", 20) }
        val radio = radio(sources = listOf(lane))
        val songs = playThrough(radio, 9)
        assertEquals(9, songs.size)
        assertTrue(songs.any { it.title.startsWith("on") })
    }

    @Test
    fun anArtistlessSeedReachesTheLanesReadAsArtistAndTitle() = runTest {
        var seen: Track? = null
        val lane = Lane(RadioLane.YOUTUBE) { seen = it; emptyList() }
        radio(stationOf(song("local:1", "Some Band - Some Song", null)), listOf(lane)).nextBatch(queueOf(seedSong))
        assertEquals("Some Song" to "Some Band", seen?.title to seen?.artistLine)
    }

    // --- Choosing ------------------------------------------------------------------------------

    @Test
    fun theSeedAndItsReuploadsNeverPlay() = runTest {
        val lane = lane(
            RadioLane.YOUTUBE,
            suggested("Seed Song", "Seed Artist"), suggested("Seed Song (Live)", "Seed Artist", 260_000),
            suggested("Seed Artist - Seed Song (Lyrics)", "Lyric Channel"), suggested("Seed Song", "Another Band"),
        )
        assertEquals(listOf("Another Band"), radio(sources = listOf(lane)).nextBatch(queueOf(seedSong)).map { it.artistLine })
    }

    @Test
    fun aQueuedSongIsNotAddedAgain() = runTest {
        val lane = lane(RadioLane.YOUTUBE, suggested("Queued", "A"), suggested("Fresh", "B"))
        val queue = queueOf(seedSong, song("local:q", "Queued", "A"))
        assertEquals(listOf("Fresh"), radio(sources = listOf(lane)).nextBatch(queue).map { it.title })
    }

    @Test
    fun spacingCountsTheSongsAlreadyQueued() = runTest {
        val lane = Lane(RadioLane.YOUTUBE) { (1..10).map { suggested("a $it", "Tail Artist") } + suggestions("other", 10) }
        val radio = radio(sources = listOf(lane))
        val queue = mutableListOf(seedSong, song("local:t", "Tail", "Tail Artist"))
        repeat(4) { queue += radio.nextBatch(queueOf(queue)) }
        queue.map { it.artistLine }.windowed(4).forEach { assertEquals(4, it.toSet().size, "$it") }
    }

    @Test
    fun filesCreditedToNightcoreAreNotOneArtist() = runTest {
        val files = (0..6).map { song("local:$it", "Title $it", "Nightcore") }
        val library = libraryOf(files)
        assertEquals(3, radio(stationOf(files[0]), listOf(LibrarySource { library }), library = library).nextBatch(queueOf(files[0])).size)
    }

    @Test
    fun aSongPlayedInTheLastFourHoursRests() = runTest {
        val library = libraryOf(
            listOf(song("local:recent", "Recent", "A"), song("local:rested", "Rested", "B")),
            lastPlayedAtMs = mapOf("local:recent" to NOW - 3 * 3_600_000, "local:rested" to NOW - 5 * 3_600_000),
        )
        val lane = lane(RadioLane.YOUTUBE, suggested("Recent", "A"), suggested("Rested", "B"))
        assertEquals(listOf("local:rested"), radio(sources = listOf(lane), library = library).nextBatch(queueOf(seedSong)).map { it.canonicalId })
    }

    @Test
    fun nothingRepeatsAcrossBatchesOrARestoreFromTheSavedSpec() = runTest {
        val source = { Lane(RadioLane.YOUTUBE) { suggestions("yt", 40) } }
        val radio = radio(sources = listOf(source()))
        val before = playThrough(radio, 18)
        val saved = Json.decodeFromString<RadioSpec>(Json.encodeToString(radio.station))
        assertEquals(radio.station, saved)
        // The restored queue is empty, so only the spec can know what has played.
        val restored = radio(saved, listOf(source()), random = Random(99))
        val after = playThrough(restored, 18)
        val titles = (before + after).map { it.title }
        assertEquals(titles.distinct(), titles)
        assertEquals(36, titles.size)
    }

    @Test
    fun aNamelessFileCanPlayAndDoesNotRepeat() = runTest {
        val files = listOf(song("local:a", "track01", null), song("local:b", "track02", null), song("local:seed", "track03", null))
        val library = libraryOf(files, features = files.associate { it.canonicalId to sound(it.canonicalId.length.toDouble()) })
        val radio = radio(stationOf(files[2]), listOf(SoundSource { library }), library = library)
        assertEquals(setOf("local:a", "local:b"), radio.nextBatch(queueOf(files[2])).map { it.canonicalId }.toSet())
        assertEquals(emptyList(), radio.nextBatch(queueOf(files)))
    }

    @Test
    fun aNewStationKeepsItsSeedsWithoutStreamUrls() {
        val seeds = (1..7).map { song("yt:$it", "Seed $it", "A", streamUrl = "https://expires.example/$it") }
        val spec = newStation(seeds, NOW)
        assertEquals(RadioSpec.MAX_SEEDS, spec.seeds.size)
        assertFalse("expires.example" in Json.encodeToString(spec))
        assertEquals("Seed 1 and 4 more", spec.title)
        assertEquals("Seed 1", newStation(seeds.take(1), NOW).title)
        assertEquals("Friday", newStation(seeds, NOW, title = "Friday").title)
        assertFailsWith<IllegalArgumentException> { newStation(emptyList(), NOW) }
    }
}
