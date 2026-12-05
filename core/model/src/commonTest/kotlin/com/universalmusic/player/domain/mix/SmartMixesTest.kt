package com.universalmusic.player.domain.mix

import com.universalmusic.player.data.history.Listen
import com.universalmusic.player.data.history.ListenLog
import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.PlaybackSource
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val NOW = 20_000 * DAY
private const val TODAY = 20_000L

internal fun mixTrack(
    id: String,
    artist: String,
    title: String = id,
    genre: String? = null,
    playable: Boolean = true,
    durationMs: Long = 200_000,
): Track {
    val provider = when {
        id.startsWith("spotify:") -> ProviderId.SPOTIFY
        id.startsWith("yt:") -> ProviderId.YOUTUBE_MUSIC
        else -> ProviderId.LOCAL
    }
    return Track(
        canonicalId = id,
        title = title,
        artists = listOf(ArtistRef("artist:$artist", artist)),
        durationMs = durationMs,
        genre = genre,
        sources = listOf(PlaybackSource(provider, id, isPlayable = playable, handle = PlaybackHandle.ProviderPlayback(provider, id))),
    )
}

/** [count] local files by [artist], ids `local:<artist>-<n>`. */
private fun files(artist: String, count: Int, genre: String? = null) =
    List(count) { mixTrack("local:$artist-$it", artist, title = "$artist song $it", genre = genre) }

/** One finished listen of each track, back to back from [startMs]. */
private fun session(startMs: Long, tracks: List<Track>): List<Listen> =
    tracks.mapIndexed { index, track -> Listen(track.canonicalId, startMs + index * 4 * MINUTE, 200_000, completed = true) }

private fun library(
    local: List<Track> = emptyList(),
    favorites: Set<String> = emptySet(),
    remembered: List<Track> = emptyList(),
    liked: List<Track> = emptyList(),
    listens: List<Listen> = emptyList(),
    historyTracks: List<Track> = emptyList(),
) = MixLibrary(local, favorites, remembered, liked, ListenLog(listens.sortedBy { it.startedAtMs }, historyTracks))

/**
 * Two groups of three artists, eight files each, played in separate sessions every evening. The
 * first five files of each artist are played often; the other three never.
 */
private fun twoCircles(): MixLibrary {
    val rock = listOf("Ada", "Bram", "Cleo").flatMap { files(it, 8) }
    val jazz = listOf("Dex", "Eli", "Fay").flatMap { files(it, 8) }
    fun often(tracks: List<Track>, evening: Int) =
        tracks.filterIndexed { i, _ -> i % 8 < 5 && (i + evening) % 2 == 0 }
    val listens = (1..20).flatMap { evening ->
        val base = NOW - evening * DAY
        session(base, often(rock, evening)) + session(base + 6 * HOUR, often(jazz, evening))
    }
    return library(local = rock + jazz, listens = listens)
}

private fun assertNoArtistTwiceInARow(mix: SmartMix) {
    mix.tracks.zipWithNext().forEach { (a, b) ->
        assertNotEquals(a.artists.first().name, b.artists.first().name, "${mix.id}: ${a.title} then ${b.title}")
    }
}

class SmartMixesTest {
    @Test
    fun artistsPlayedInTheSameSessionsFormOneMixEach() {
        val mixes = buildSmartMixes(twoCircles(), NOW, TODAY)

        assertEquals(2, mixes.size)
        val groups = mixes.map { it.identity.artists.toSet() }.toSet()
        assertEquals(setOf(setOf("Ada", "Bram", "Cleo"), setOf("Dex", "Eli", "Fay")), groups)
        mixes.forEach { mix ->
            assertEquals(MixBond.PLAYED_TOGETHER, (mix.identity as MixIdentity.Circle).bond)
            assertTrue(mix.tracks.size in MIX_MIN_TRACKS..MIX_TARGET_TRACKS, "${mix.tracks.size} tracks")
            assertEquals(mix.tracks.size, mix.tracks.distinctBy { it.canonicalId }.size)
            assertNoArtistTwiceInARow(mix)
        }
    }

    @Test
    fun theSameDayGivesTheSameMixesAndTheNextDayReordersThem() {
        val library = twoCircles()

        val today = buildSmartMixes(library, NOW, TODAY)
        assertEquals(today, buildSmartMixes(library, NOW, TODAY))
        val tomorrow = buildSmartMixes(library, NOW, TODAY + 1)
        assertNotEquals(today.map { mix -> mix.tracks.map { it.canonicalId } }, tomorrow.map { mix -> mix.tracks.map { it.canonicalId } })
    }

    @Test
    fun aSongPlayedInTheLastFewHoursStaysOut() {
        val base = twoCircles()
        val justPlayed = base.local.first { it.canonicalId == "local:Ada-0" }
        val library = base.copy(
            history = base.history.copy(listens = base.history.listens + Listen(justPlayed.canonicalId, NOW - HOUR, 200_000, true)),
        )

        val ids = buildSmartMixes(library, NOW, TODAY).flatMap { mix -> mix.tracks.map { it.canonicalId } }

        assertFalse("local:Ada-0" in ids)
        assertTrue(ids.isNotEmpty())
    }

    @Test
    fun aMostlySkippedSongStaysOut() {
        val base = twoCircles()
        val skips = List(4) { Listen("local:Bram-6", NOW - (2 + it) * DAY, 5_000, completed = false) }
        val library = base.copy(history = base.history.copy(listens = (base.history.listens + skips).sortedBy { it.startedAtMs }))

        val ids = buildSmartMixes(library, NOW, TODAY).flatMap { mix -> mix.tracks.map { it.canonicalId } }

        assertFalse("local:Bram-6" in ids)
    }

    @Test
    fun aRecordingFromTwoSourcesAppearsOnceAsTheCopyLibraryKeeps() {
        val base = twoCircles()
        // Every Ada file is also liked on Spotify; the local file is the copy Library shows.
        val spotifyCopies = base.local.filter { it.artists.first().name == "Ada" }
            .map { mixTrack("spotify:${it.canonicalId.substringAfter(':')}", "Ada", title = it.title) }
        val library = base.copy(liked = spotifyCopies, favorites = spotifyCopies.map { it.canonicalId }.toSet())

        val tracks = buildSmartMixes(library, NOW, TODAY).flatMap { it.tracks }

        assertTrue(tracks.none { it.canonicalId.startsWith("spotify:") })
        assertEquals(tracks.size, tracks.distinctBy { it.title }.size)
        assertTrue(tracks.any { it.canonicalId.startsWith("local:Ada") })
    }

    @Test
    fun historyOnlyCopiesKeepTheLibraryVersionAndStillShareItsRest() {
        val local = listOf("Bram", "Cleo").flatMap { files(it, 6) }
        val heart = mixTrack("yt:ada-heart", "Ada", title = "Ada song")
        val historyCopy = mixTrack("spotify:ada-copy", "Ada", title = heart.title)
        val historyOnly = List(2) { mixTrack("spotify:ada-other-$it", "Ada", title = "Another Ada song $it") }
        val listens = session(NOW - DAY, local + historyOnly + historyCopy)
        val library = library(
            local = local,
            favorites = setOf(heart.canonicalId),
            remembered = listOf(heart),
            listens = listens,
            historyTracks = historyOnly + historyCopy,
        )

        val songs = buildSmartMixes(library, NOW, TODAY).single().tracks
        assertTrue(heart in songs, "the heart is the copy Library shows")
        assertFalse(historyCopy in songs)
        assertTrue(songs.containsAll(historyOnly), "unique recordings still join from history")

        val heardRecently = library.copy(
            history = library.history.copy(
                listens = listens + Listen(historyCopy.canonicalId, NOW - HOUR, 200_000, true),
            ),
        )
        val rested = buildSmartMixes(heardRecently, NOW, TODAY).single().tracks
        assertFalse(heart in rested, "the history copy was heard an hour ago")
        assertFalse(historyCopy in rested)
        assertTrue(rested.containsAll(historyOnly))
    }

    @Test
    fun aPlayOfTheHiddenCopyCountsForTheKeptOne() {
        val base = twoCircles()
        val local = base.local.first { it.canonicalId == "local:Cleo-2" }
        val spotify = mixTrack("spotify:Cleo-2", "Cleo", title = local.title)
        val library = base.copy(
            liked = listOf(spotify),
            history = base.history.copy(listens = base.history.listens + Listen(spotify.canonicalId, NOW - HOUR, 200_000, true)),
        )

        val ids = buildSmartMixes(library, NOW, TODAY).flatMap { mix -> mix.tracks.map { it.canonicalId } }

        assertFalse("local:Cleo-2" in ids, "played an hour ago as its Spotify copy")
        assertFalse("spotify:Cleo-2" in ids)
    }

    @Test
    fun onlyPlayableTracksAndFilesStillInTheScanJoin() {
        val base = twoCircles()
        val gone = mixTrack("local:Ada-gone", "Ada")
        val greyed = mixTrack("spotify:Ada-greyed", "Ada", playable = false)
        val library = base.copy(
            favorites = setOf(gone.canonicalId, greyed.canonicalId),
            remembered = listOf(gone, greyed),
        )

        val ids = buildSmartMixes(library, NOW, TODAY).flatMap { mix -> mix.tracks.map { it.canonicalId } }

        assertFalse(gone.canonicalId in ids)
        assertFalse(greyed.canonicalId in ids)
    }

    @Test
    fun aHeartedFileThatWasDeletedDoesNotHideItsLiveSpotifyCopy() {
        val artists = listOf("Gil", "Hana", "Ivo", "Jun", "Kai", "Lea")
        val liked = (0 until 60).map { i ->
            val artist = artists[(i / 3) % 3 + if (i < 30) 0 else 3]
            mixTrack("spotify:$artist-$i", artist, title = "$artist liked $i")
        }
        // Each song was also a local file, hearted, then deleted: Kainos still remembers it.
        val deleted = liked.map { mixTrack("local:${it.canonicalId.substringAfter(':')}", it.artists.first().name, title = it.title) }
        val withGhosts = library(liked = liked, favorites = deleted.map { it.canonicalId }.toSet(), remembered = deleted)

        val mixes = buildSmartMixes(withGhosts, NOW, TODAY)

        assertTrue(mixes.isNotEmpty())
        assertEquals(buildSmartMixes(library(liked = liked), NOW, TODAY).map { it.tracks }, mixes.map { it.tracks })
    }

    @Test
    fun aMixKeepsEverySongItsArtistsCanSpaceOut() {
        // Twelve tagged files, 5/4/3 by artist: exactly enough for one mix, and always spaceable.
        val local = files("Mara", 5, genre = "Ambient") + files("Noor", 4, genre = "Ambient") + files("Otto", 3, genre = "Ambient")
        for (day in TODAY until TODAY + 60) {
            val mix = buildSmartMixes(library(local = local), NOW, day).singleOrNull()
            assertEquals(12, mix?.tracks?.size, "day $day")
            assertNoArtistTwiceInARow(mix!!)
        }
    }

    @Test
    fun spacingNeverDropsASongWhenAnOrderWithoutRepeatsExists() {
        val drawn = "BCBCBCBAAAAA".mapIndexed { i, artist -> "$artist$i" }

        val spaced = spaceByArtist(drawn) { it.first() }

        assertEquals(drawn.sorted(), spaced.sorted())
        spaced.zipWithNext().forEach { (a, b) -> assertNotEquals(a.first(), b.first(), spaced.toString()) }
    }

    @Test
    fun aMixBlendsFamiliarFavoritesWithLessPlayedSongs() {
        val mix = buildSmartMixes(twoCircles(), NOW, TODAY).first()
        val share = mix.freshCount.toDouble() / mix.tracks.size
        assertTrue(share in 0.25..0.6, "fresh share $share")
    }

    @Test
    fun aNewListenerWithOnlyLikedSongsStillGetsAMix() {
        // Liked in bursts: each artist's songs sit near two others' in the Liked order.
        val artists = listOf("Gil", "Hana", "Ivo", "Jun", "Kai", "Lea")
        val liked = (0 until 60).map { i ->
            val artist = artists[(i / 3) % 3 + if (i < 30) 0 else 3]
            mixTrack("spotify:$artist-$i", artist, title = "$artist liked $i")
        }

        val mixes = buildSmartMixes(library(liked = liked), NOW, TODAY)

        assertTrue(mixes.isNotEmpty())
        mixes.forEach { mix ->
            assertTrue(mix.tracks.size >= MIX_MIN_TRACKS)
            assertNoArtistTwiceInARow(mix)
        }
        assertEquals(MixBond.LIKED_TOGETHER, (mixes.first().identity as MixIdentity.Circle).bond)
    }

    @Test
    fun heartsWithNothingThatGroupsFallBackToOneFavoritesMix() {
        val hearted = (0 until 20).map { mixTrack("spotify:h$it", "Artist ${it % 5}") }

        val mixes = buildSmartMixes(
            library(favorites = hearted.map { it.canonicalId }.toSet(), remembered = hearted),
            NOW,
            TODAY,
        )

        assertEquals(1, mixes.size)
        assertTrue(mixes.single().identity is MixIdentity.Favorites)
    }

    @Test
    fun localFilesSharingAGenreTagMakeAGenreMix() {
        val local = files("Mara", 6, genre = "Ambient") + files("Noor", 6, genre = "ambient; Drone") + files("Otto", 6, genre = "Ambient")

        val mixes = buildSmartMixes(library(local = local), NOW, TODAY)

        val genre = mixes.single().identity as MixIdentity.Genre
        assertEquals("Ambient", genre.genre)
        assertEquals(setOf("Mara", "Noor", "Otto"), genre.artists.toSet())
    }

    @Test
    fun anArtistsLocalGenreCarriesToTheirUntaggedStreamedSongs() {
        // Nine tagged files are too few alone; each artist's hearted Spotify songs have no tags.
        val local = listOf("Mara", "Noor", "Otto").flatMap { files(it, 3, genre = "Ambient") }
        val streamed = listOf("Mara", "Noor", "Otto").flatMap { artist ->
            List(2) { mixTrack("spotify:$artist-s$it", artist, title = "$artist single $it") }
        }
        val untaggedLoner = files("Pia", 4)

        val mixes = buildSmartMixes(
            library(local = local + untaggedLoner, favorites = streamed.map { it.canonicalId }.toSet(), remembered = streamed),
            NOW,
            TODAY,
        )

        val mix = mixes.single()
        assertEquals("Ambient", (mix.identity as MixIdentity.Genre).genre)
        assertEquals((local + streamed).map { it.canonicalId }.toSet(), mix.tracks.map { it.canonicalId }.toSet())
    }

    @Test
    fun aCircleIsNamedForAnArtistWhoseSongsAreInIt() {
        // Four artists played together; every Ada song was heard an hour ago, so Ada rests today.
        val local = listOf("Ada", "Bram", "Cleo", "Dex").flatMap { files(it, 8) }
        val listens = (1..20).flatMap { evening -> session(NOW - evening * DAY, local.filterIndexed { i, _ -> (i + evening) % 2 == 0 }) } +
            session(NOW - HOUR, local.filter { it.artists.first().name == "Ada" })
        val library = library(local = local, listens = listens)

        for (day in TODAY until TODAY + 30) {
            buildSmartMixes(library, NOW, day).forEach { mix ->
                val lead = mix.identity.artists.first()
                assertEquals("circle:${lead.lowercase()}", mix.id, "day $day")
                assertTrue(mix.tracks.any { it.artists.first().name == lead }, "day $day: ${mix.id}")
            }
        }
    }

    @Test
    fun anArtistsGenreIsTheirMostUsedTagWhateverItsCase() {
        // Mara tags four files Ambient (in two spellings) and three Drone: her streamed songs are Ambient.
        val mara = listOf("Ambient", "Ambient", "ambient", "ambient", "Drone", "Drone", "Drone")
            .mapIndexed { i, tag -> mixTrack("local:Mara-$i", "Mara", title = "Mara song $i", genre = tag) }
        val others = listOf("Noor", "Otto", "Pia").flatMap { files(it, 4, genre = "Ambient") }
        val streamed = List(2) { mixTrack("spotify:Mara-s$it", "Mara", title = "Mara single $it") }

        val mixes = buildSmartMixes(
            library(local = mara + others, favorites = streamed.map { it.canonicalId }.toSet(), remembered = streamed),
            NOW,
            TODAY,
        )

        val ambient = mixes.single { (it.identity as? MixIdentity.Genre)?.genre == "Ambient" }
        assertTrue(ambient.tracks.map { it.canonicalId }.containsAll(streamed.map { it.canonicalId }), ambient.tracks.map { it.canonicalId }.toString())
    }

    @Test
    fun aGreyedOutSpotifyCopyDoesNotHideAPlayableYouTubeOne() {
        val hearted = (0 until 20).map { mixTrack("yt:h$it", "Artist ${it % 5}", title = "Song $it") }
        // The same songs are in Liked Songs, but Spotify cannot play them in this region.
        val greyed = hearted.map { mixTrack("spotify:h${it.canonicalId.substringAfter(':')}", it.artists.first().name, title = it.title, playable = false) }
        val favorites = hearted.map { it.canonicalId }.toSet()

        val alone = buildSmartMixes(library(favorites = favorites, remembered = hearted), NOW, TODAY)
        val withGreyed = buildSmartMixes(library(favorites = favorites, remembered = hearted, liked = greyed), NOW, TODAY)

        assertTrue(alone.isNotEmpty())
        assertEquals(alone.map { it.tracks }, withGreyed.map { it.tracks })
    }

    @Test
    fun aHeartedSongSpotifyNowGreysOutStaysOutDespiteItsOlderPlayableSnapshot() {
        val hearted = (0 until 20).map { mixTrack("spotify:h$it", "Artist ${it % 5}", title = "Song $it") }
        // The heart saved the song while it played; Liked Songs now says Spotify cannot play it.
        val nowGreyed = mixTrack("spotify:h0", "Artist 0", title = "Song 0", playable = false)

        val mixes = buildSmartMixes(
            library(favorites = hearted.map { it.canonicalId }.toSet(), remembered = hearted, liked = listOf(nowGreyed)),
            NOW,
            TODAY,
        )

        assertTrue(mixes.isNotEmpty())
        assertFalse(mixes.any { mix -> mix.tracks.any { it.canonicalId == "spotify:h0" } })
    }

    @Test
    fun twoCopiesOfOneRecordingFromTheSameSourceShareASlotAndARest() {
        // Every Ada song also sits in a second folder, and Hide duplicates groups only across sources.
        val base = twoCircles()
        val copies = base.local.filter { it.artists.first().name == "Ada" }
            .map { mixTrack(it.canonicalId.replace("local:", "local:copy-"), "Ada", title = it.title) }
        val library = base.copy(
            local = base.local + copies,
            // The other copy of Ada's first song played an hour ago.
            history = base.history.copy(listens = base.history.listens + Listen("local:copy-Ada-0", NOW - HOUR, 200_000, true)),
        )

        val mixes = buildSmartMixes(library, NOW, TODAY)

        assertTrue(mixes.isNotEmpty())
        val titles = mixes.flatMap { mix -> mix.tracks.map { it.title } }
        assertEquals(titles.size, titles.distinct().size, "a recording appears twice: $titles")
        assertFalse("Ada song 0" in titles)
    }

    @Test
    fun mixArtistNamesKeepBandPunctuationAndPreferAnExistingSoloCredit() {
        val bandNames = listOf("Tyler, The Creator", "AC/DC", "Simon & Garfunkel", "Florence + The Machine", "Earth, Wind & Fire")
        val local = files("Ada & Bram", 3) + files("Ada feat. Cleo - Topic", 3) + files("Ada", 3) +
            bandNames.flatMap { files(it, 3) }
        val library = library(local = local, listens = session(NOW - DAY, local))

        val mix = buildSmartMixes(library, NOW, TODAY).single()

        assertEquals((bandNames + "Ada").toSet(), mix.identity.artists.toSet())
    }

    @Test
    fun anArtistsYouTubeChannelIsTheSameArtist() {
        // Ada's YouTube uploads come from "Ada - Topic" and are played in the same evenings.
        val base = twoCircles()
        val uploads = List(4) { mixTrack("yt:ada-$it", "Ada - Topic", title = "Ada upload $it") }
        val listens = (1..20).flatMap { evening -> session(NOW - evening * DAY + 3 * HOUR, uploads + base.local.filter { it.artists.first().name == "Bram" }.take(2)) }
        val library = base.copy(history = ListenLog((base.history.listens + listens).sortedBy { it.startedAtMs }, uploads))

        val mixes = buildSmartMixes(library, NOW, TODAY)

        assertTrue(mixes.isNotEmpty())
        mixes.forEach { mix ->
            assertFalse("Ada - Topic" in mix.identity.artists, "${mix.id}: ${mix.identity.artists}")
            mix.tracks.map { it.artists.first().name.removeSuffix(" - Topic") }.zipWithNext().forEach { (a, b) ->
                assertNotEquals(a, b, "${mix.id}: ${mix.tracks.map { it.title }}")
            }
        }
    }

    @Test
    fun tooLittleMusicGivesNoMixes() {
        assertEquals(emptyList(), buildSmartMixes(library(local = files("Solo", 30)), NOW, TODAY))
        assertEquals(emptyList(), buildSmartMixes(library(), NOW, TODAY))
    }

    @Test
    fun noMoreThanFourMixesAndNoSongInTwo() {
        val artists = List(24) { "Band $it" }
        val local = artists.flatMap { files(it, 6) }
        val listens = (1..60).flatMap { evening ->
            val group = artists.chunked(3)[evening % 8]
            session(NOW - evening * DAY, local.filter { it.artists.first().name in group }.filterIndexed { i, _ -> i % 2 == evening % 2 })
        }

        val mixes = buildSmartMixes(library(local = local, listens = listens), NOW, TODAY)

        assertEquals(MIX_LIMIT, mixes.size)
        val ids = mixes.flatMap { mix -> mix.tracks.map { it.canonicalId } }
        assertEquals(ids.size, ids.toSet().size)
    }
}
