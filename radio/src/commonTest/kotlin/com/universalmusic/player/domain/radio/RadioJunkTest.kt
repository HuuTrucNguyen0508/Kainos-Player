package com.universalmusic.player.domain.radio

import kotlin.test.Test
import kotlin.test.assertEquals

class RadioJunkTest {
    private fun kept(title: String, artist: String = "Someone", durationMs: Long? = LENGTH, seed: String = "Plain Song", seedArtist: String = "Seed Artist", seedMs: Long? = LENGTH): Boolean =
        RadioJunk.fits(
            RadioJunk.version(title, listOf(artist), durationMs),
            RadioJunk.version(seed, listOf(seedArtist), seedMs),
        ) && !RadioJunk.isNeverASong(title, listOf(artist))

    private fun assertDropped(vararg titles: String, seed: String = "Plain Song") =
        assertEquals(emptyList(), titles.filter { kept(it, seed = seed) }, "should be dropped")

    private fun assertKept(vararg titles: String, seed: String = "Plain Song") =
        assertEquals(emptyList(), titles.filterNot { kept(it, seed = seed) }, "should be kept")

    @Test
    fun uploadsThatAreNotTheSongAreDropped() = assertDropped(
        "Harbour (Slowed)", "Harbour (Slowed + Reverb)", "Harbour (Slowed Down Version)", "harbour super slowed",
        "Harbour - 8D Audio", "Song (16D)", "Song [360 Audio]", "BASS BOOSTED | EXTREME DEEP BASS",
        "Harbour (Calm Loop)", "Theme [1 Hour Loop]", "Rain Song (10 Hours)", "2 HOUR MIX Epic Battle Music",
        "1 Hour of Emotional Piano Music", "Album Name (Full Album)", "Composer Best of Epic Vocal Music Collection",
    )

    @Test
    fun realTitlesWithTheSameWordsStay() = assertKept(
        "Best of You", "Best of Me", "Best of You (Official Music Video)", "Loop", "24 Hours (feat. Guest)", "10,000 Hours",
        "After Hours", "360", "3D (feat. Guest)", "Let Me Down Slowly", "Slow Down", "Bassline",
        "All About That Bass", "Instrument", "Karaoke", "Playlist", "Speed of Light", "Full Moon (Full Version)", "Non-Stop",
    )

    @Test
    fun aTitleAfterTheArtistIsNotANote() {
        assertEquals(true, kept("Sirup - Loop", artist = "Sirup"))
        assertEquals(true, kept("Kara - Speed Up", artist = "Kara"))
    }

    @Test
    fun lengthRulesOutSnippetsAndMixes() {
        assertEquals(false, kept("Song", durationMs = 44_000))
        assertEquals(true, kept("Song", durationMs = 45_000))
        assertEquals(false, kept("Song", durationMs = 15 * 60_000L + 1))
        assertEquals(true, kept("Song", durationMs = 20 * 60_000L, seedMs = 13 * 60_000L))
        assertEquals(true, kept("Song", durationMs = null))
    }

    @Test
    fun spedUpUploadsNeedASeedLikeThem() {
        val fast = arrayOf("Harbour - Sped Up", "Harbour (Speed)", "harbour [ sped up ] lyrics", "HARBOUR DRILL SPED UP")
        assertDropped(*fast)
        assertKept(*fast, seed = "Lantern (Sped Up)")
        assertKept(*fast, seed = "「Nightcore」→ Lantern")
    }

    @Test
    fun nightcoreIsNeverJunk() {
        assertKept("Nightcore - Lantern (Female Version)", "Lantern (Nightcore)")
        assertEquals(true, kept("Lantern (Sped Up Version)", artist = "sped up nightcore"))
    }

    @Test
    fun voicelessVersionsNeedASeedLikeThem() {
        val voiceless = arrayOf("Harbour - Instrumental", "Harbour (Inst.)", "港 (Off Vocal)", "Harbour (Karaoke Version)", "港 (カラオケ)")
        assertDropped(*voiceless)
        assertKept(*voiceless, seed = "Sky (Instrumental)")
        assertEquals(false, kept("Harbour", artist = "Sing King Karaoke"))
    }

    @Test
    fun anInstrumentalSoundtrackHasNoSuchNoteAndStays() = assertKept("Harbour (Main Theme)", "Harbour (Original Soundtrack)")
}
