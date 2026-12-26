package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.model.PlaybackHandle
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.radio.RadioCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

private fun runs(vararg texts: String) = """{"runs":[${texts.joinToString(",") { """{"text":"$it"}""" }}]}"""

private fun found(id: String, title: String, vararg credits: String) = """{"musicResponsiveListItemRenderer":{
    "flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":${runs(title)}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":${runs(*credits)}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":${runs("2.3B plays")}}}],
    "playlistItemData":{"videoId":"$id"}}}"""

private fun results(vararg items: String) = """{"responseContext":{},"contents":{"tabbedSearchResultsRenderer":{"tabs":[
    {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[${items.joinToString(",")}]}}]}}}}]}}}"""

private fun queued(id: String, title: String, length: String, vararg credits: String) =
    """{"videoId":"$id","title":${runs(title)},"longBylineText":${runs(*credits)},"lengthText":${runs(length)}}"""

private fun queue(vararg items: String) = """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{
    "watchNextTabbedResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"musicQueueRenderer":{"content":{
    "playlistPanelRenderer":{"contents":[${items.joinToString(",")}]}}}}}}]}}}}}"""

private const val DOT = " • "

private val SEARCH = results(
    found("live", "Careless Whisper (Live)", "George Michael", DOT, "Live", DOT, "5:00"),
    found("cover", "Careless Whisper", "Luke Muzzic", DOT, "Careless Whisper", DOT, "5:00"),
    found("album", "Careless Whisper", "George Michael", DOT, "Make It Big", DOT, "6:33"),
    found("single", "Careless Whisper", "George Michael", DOT, "The Final", DOT, "5:03"),
)

private val QUEUE = queue(
    """{"playlistPanelVideoRenderer":${queued("single", "Careless Whisper", "5:03", "George Michael", DOT, "The Final", DOT, "1984")}}""",
    """{"playlistPanelVideoWrapperRenderer":{
        "primaryRenderer":{"playlistPanelVideoRenderer":${queued("maneater", "Maneater", "4:34", "Daryl Hall", " & ", "John Oates", DOT, "H2O", DOT, "1982")}},
        "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":${queued("maneater-video", "Maneater", "4:32", "Daryl Hall", DOT, "9M views")}}}]}}""",
    """{"playlistPanelVideoRenderer":{"videoId":"broken","title":{}}}""",
    """{"playlistPanelVideoRenderer":${queued("mix", "One Hour", "1:01:05", "Somebody")}}""",
)

class YouTubeMusicTest {
    @Test
    fun theRadioFollowsTheCatalogueCopyThatIsTheSameRecording() = runTest {
        val rig = RadioLookupRig(this) { json(if (it.url.encodedPath.endsWith("/search")) SEARCH else QUEUE) }

        val songs = YouTubeMusicSource(rig.lookups).similarTo(localSong())

        assertTrue(""""query":"George Michael Careless Whisper","params":"EgWKAQIIAWoKEAkQBRAKEAMQBA=="""" in rig.body(0))
        assertTrue(""""clientName":"WEB_REMIX"""" in rig.body(0))
        assertTrue(""""videoId":"single","playlistId":"RDAMVMsingle"""" in rig.body(1))
        assertEquals(listOf("Maneater", "One Hour"), songs.map { it.title })
        assertEquals(listOf("Daryl Hall", "John Oates"), songs.first().artists)
        assertEquals(listOf<Long?>(274_000, 3_665_000), songs.map { it.durationMs })
    }

    @Test
    fun suggestionsAreShapedLikeTheProvidersOwnMixEntries() = runTest {
        val rig = RadioLookupRig(this) { json(QUEUE) }

        val track = YouTubeMusicSource(rig.lookups).similarTo(streamedSong(ProviderId.YOUTUBE_MUSIC, "single")).first().track!!

        assertEquals("yt:maneater", track.canonicalId)
        assertEquals("yt-artist-Daryl Hall", track.artists.first().canonicalId)
        assertEquals("yt-album-maneater" to "YouTube Music", track.album?.let { it.canonicalId to it.title })
        assertEquals("https://i.ytimg.com/vi/maneater/hqdefault.jpg", track.artwork?.url)
        val source = track.sources.single()
        assertTrue(source.isPlayable)
        assertNull(source.streamUrl)
        assertEquals(PlaybackHandle.ProviderPlayback(ProviderId.YOUTUBE_MUSIC, "maneater"), source.handle)
    }

    @Test
    fun aYouTubeSeedNeedsNoSearch() = runTest {
        val rig = RadioLookupRig(this) { json(QUEUE) }

        YouTubeMusicSource(rig.lookups).similarTo(streamedSong(ProviderId.YOUTUBE_MUSIC, "single"))

        assertEquals(listOf("/youtubei/v1/next"), rig.paths)
    }

    @Test
    fun theFinderTakesOnlyTheSameRecording() = runTest {
        val rig = RadioLookupRig(this) { json(SEARCH) }
        val finder = YouTubeTrackFinder(rig.lookups)

        assertEquals("yt:single", finder.find(RadioCandidate("Careless Whisper", listOf("George Michael"), 300_000))?.canonicalId)
        assertEquals("yt:album", finder.find(RadioCandidate("Careless Whisper", listOf("George Michael"), 392_000))?.canonicalId)
        assertNull(finder.find(RadioCandidate("Careless Whisper", listOf("Seether"), 300_000)))
        assertNull(finder.find(RadioCandidate("Careless Whisper", listOf("George Michael"), 344_000)))
        // Listed without a length, any edition of that name will do.
        assertEquals("yt:album", finder.find(RadioCandidate("Careless Whisper", listOf("George Michael")))?.canonicalId)
    }

    @Test
    fun aCandidateThatAlreadyPlaysOnYouTubeKeepsItsCopy() = runTest {
        val rig = RadioLookupRig(this) { json(SEARCH) }
        val track = streamedSong(ProviderId.YOUTUBE_MUSIC, "own")

        assertSame(track, YouTubeTrackFinder(rig.lookups).find(RadioCandidate("Careless Whisper", listOf("George Michael"), track = track)))
        assertTrue(rig.requests.isEmpty())
    }

    @Test
    fun aMissIsRememberedAndAnOutageIsNot() = runTest {
        var down = true
        val rig = RadioLookupRig(this) { if (down) failing(500) else json(results()) }
        val song = RadioCandidate("Careless Whisper", listOf("George Michael"), 300_000)

        assertFailsWith<RadioLookupException> { YouTubeTrackFinder(rig.lookups).find(song) }
        down = false
        assertNull(YouTubeTrackFinder(rig.lookups).find(song))
        assertNull(YouTubeTrackFinder(rig.lookups()).find(song))

        assertEquals(2, rig.requests.size)
    }

    @Test
    fun theLaneAndTheFinderShareOneSearch() = runTest {
        val rig = RadioLookupRig(this) { json(if (it.url.encodedPath.endsWith("/search")) SEARCH else QUEUE) }

        val lane = async { YouTubeMusicSource(rig.lookups).similarTo(localSong()) }
        val copy = async { YouTubeTrackFinder(rig.lookups).find(RadioCandidate("Careless Whisper", listOf("George Michael"), 300_000)) }
        lane.await()

        assertEquals("yt:single", copy.await()?.canonicalId)
        assertEquals(1, rig.paths.count { it.endsWith("/search") })
    }

    @Test
    fun anAnswerWithoutContentsIsAFailure() = runTest {
        val rig = RadioLookupRig(this) { json("""{"responseContext":{},"error":{"code":400}}""") }

        assertFailsWith<RadioLookupException> { YouTubeMusicSource(rig.lookups).similarTo(localSong()) }
    }
}
