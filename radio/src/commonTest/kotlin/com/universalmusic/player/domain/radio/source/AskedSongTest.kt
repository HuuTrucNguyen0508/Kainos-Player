package com.universalmusic.player.domain.radio.source

import com.universalmusic.player.domain.matching.RecordingFacts
import com.universalmusic.player.domain.model.ProviderId
import com.universalmusic.player.domain.radio.RadioCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AskedSongTest {
    @Test
    fun aTitleWithoutAnArtistIsNotAskedAbout() {
        assertFalse(AskedSong.of(localSong(artist = null)).isAskable)
        assertFalse(AskedSong.of(localSong(artist = "Unknown artist")).isAskable)
        assertFalse(AskedSong.of(RadioCandidate("Careless Whisper", emptyList())).isAskable)
    }

    @Test
    fun anUncreditedFileIsReadFromItsArtistDashTitle() {
        val song = AskedSong.of(localSong(title = "George Michael - Careless Whisper (Official Video)", artist = null))

        assertEquals("George Michael Careless Whisper", song.readings.single().searchText)
    }

    @Test
    fun aCreditedTitleWithADashIsNotReadAsACredit() {
        val song = AskedSong.of(localSong(title = "Careless Whisper - Live at Wembley"))

        assertEquals(listOf("George Michael"), song.readings.map { it.artist })
    }

    @Test
    fun anUploadByAnotherChannelIsAlsoReadByItsTitle() {
        val upload = streamedSong(ProviderId.YOUTUBE_MUSIC, "v1", "George Michael - Careless Whisper (Lyrics)", artist = "80s Lyrics")

        assertTrue(AskedSong.of(upload).isSameAs(RecordingFacts("Careless Whisper", "George Michael", CARELESS_WHISPER_MS)))
    }

    @Test
    fun aLiveTakeAnotherArtistAndAnotherLengthAreOtherSongs() {
        val song = AskedSong.of(localSong())

        assertTrue(song.isSameAs(RecordingFacts("Careless Whisper (Remastered)", "George Michael", 302_000)))
        assertFalse(song.isSameAs(RecordingFacts("Careless Whisper (Live in Paris, 1988)", "George Michael", 300_000)))
        assertFalse(song.isSameAs(RecordingFacts("Careless Whisper", "Seether", 300_000)))
        assertFalse(song.isSameAs(RecordingFacts("Careless Whisper", "George Michael", 390_000)))
    }

    private fun AskedSong.pick(vararg listed: Pair<RecordingFacts, List<String>>) =
        identify(listed.toList(), { it.second }) { it.first }?.first?.artist

    private fun listing(title: String, vararg artists: String, durationMs: Long = 200_000) =
        RecordingFacts(title, artists.first(), durationMs) to artists.toList()

    @Test
    fun aSeedIsFoundUnderAnotherCreditOfTheSameSong() {
        val song = AskedSong.of(localSong("Tainted Notes, Fractured Verses", "Minase", 200_000))
        val store = listing("Tainted Notes, Fractured Verses", "Wuthering Waves", "Minase")

        assertEquals("Wuthering Waves", song.pick(listing("Tainted Notes, Fractured Verses", "Cover Band"), store))
        assertFalse(song.isSameAs(store.first), "a copy to play needs the stricter answer")
        assertNull(song.pick(listing("Tainted Notes, Fractured Verses", "Wuthering Waves", "Minase", durationMs = 260_000)))
        assertNull(song.pick(listing("Another Song", "Wuthering Waves", "Minase")))
    }

    @Test
    fun aSeedIsFoundWithItsArtistInAnotherScript() {
        val song = AskedSong.of(localSong("Stellar Stellar", "Hoshimachi Suisei", 200_000))

        assertEquals("星街すいせい", song.pick(listing("Stellar Stellar", "Some Singer"), listing("Stellar Stellar", "星街すいせい")))
        assertNull(song.pick(listing("Stellar Stellar", "Some Singer")))
        assertNull(song.pick(listing("Stellar Stellar", "星街すいせい", durationMs = 150_000)))
    }

    @Test
    fun anUntaggedFileIsFoundWhenItsNameHoldsTitleAndArtist() {
        val song = AskedSong.of(localSong("Nightcore Dirty Thoughts lyrics Chloe Adams", null, 150_000))

        assertTrue(song.isAskable)
        assertEquals(listOf("dirty thoughts chloe adams"), song.searches)
        assertEquals("Chloe Adams", song.pick(listing("Dirty Thoughts", "Somebody Else"), listing("Dirty", "Thoughtful"), listing("Dirty Thoughts", "Chloe Adams")))
        assertNotEquals(song.cacheKey, AskedSong.of(localSong("Nightcore Dirty Laundry Chloe Adams", null, 150_000)).cacheKey)
    }

    @Test
    fun aMissingLengthIsForgivenOnlyWhenTheSongHasNoneEither() {
        val unmeasured = RecordingFacts("Careless Whisper", "George Michael")

        assertFalse(AskedSong.of(localSong()).isSameAs(unmeasured))
        assertTrue(AskedSong.of(localSong(durationMs = null)).isSameAs(unmeasured))
    }

    @Test
    fun aSearchDropsPresentationNotesAndKeepsVersions() {
        fun title(raw: String, artist: String = "Queen") = RecordingFacts(raw, artist).searchTitle

        assertEquals("Bohemian Rhapsody", title("Bohemian Rhapsody - 2011 Remaster"))
        assertEquals("Don't Stop Me Now", title("Don't Stop Me Now (Official Video)"))
        assertEquals("Under Pressure Live at Wembley", title("Under Pressure (feat. David Bowie) (Live at Wembley)"))
        assertEquals("Died In Your Arms I Just", title("(I Just) Died In Your Arms", "Cutting Crew"))
    }

    @Test
    fun aYouTubeChannelIsSearchedByTheArtistsName() {
        val facts = RecordingFacts("George Michael - Careless Whisper (Official Video)", "George Michael - Topic", fromYouTube = true)

        assertEquals("George Michael Careless Whisper", facts.searchText)
    }

    @Test
    fun theCacheKeyTellsLengthsApartButNotSpelling() {
        assertEquals(AskedSong.of(localSong()).cacheKey, AskedSong.of(localSong(title = "careless whisper")).cacheKey)
        assertNotEquals(AskedSong.of(localSong()).cacheKey, AskedSong.of(localSong(durationMs = 390_000)).cacheKey)
        assertFalse('\u0000' in AskedSong.of(localSong()).cacheKey)
    }
}
