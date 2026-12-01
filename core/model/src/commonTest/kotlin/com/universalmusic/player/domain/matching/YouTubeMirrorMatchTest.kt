package com.universalmusic.player.domain.matching

import com.universalmusic.player.domain.model.ArtistRef
import com.universalmusic.player.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YouTubeMirrorMatchTest {
    /** Real YouTube Data API results (2026-12-01) for hearts that used to fail with "No suitable YouTube match found." */
    @Test
    fun realSearchesPickTheRecord() {
        val picked = searches.associate { it.seed.title to YouTubeMirrorMatch.best(it.seed, it.results)?.let { t -> t.title to t.artists.single().name } }
        assertEquals("Delectable" to "Lindsxy Mesenburg - Topic", picked["Delectable"])
        assertEquals("More Than A Feeling" to "Declan J Donovan - Topic", picked["More Than A Feeling"])
        assertEquals("Arlo" to "Micah Yoo - Topic", picked["Arlo"])
        assertEquals("GASSHOW" to "illion - Topic", picked["GASSHOW"])
        // No artist upload; a lyric channel's "Artist - Song" of the same length is the record.
        assertEquals("Shy Martin - can I call you back? (Lyrics)" to "WaveMusic", picked["can I call you back?"])
        assertEquals("Mark Sixma - Million Miles" to "Armada Music TV", picked["Million Miles"])
        // Only the music video (52 s longer), translated lyric uploads and covers: honest no match.
        assertNull(picked["Summer Tights"])
        // The artist's uploads run 7 s and more over the album cut.
        assertNull(picked["BETTER"])
    }

    @Test
    fun versionsCoversAndOtherSongsAreRejected() {
        val seed = spotify("Million Miles", "Mark Sixma", 202_968)
        listOf(
            youtube("Mark Sixma - Million Miles (Mark Sixma Club Mix)", "A State Of Trance", 203_000),
            youtube("Million Miles (Extended Mix)", "Mark Sixma - Topic", 203_000),
            youtube("Mark Sixma - Million Miles (Acoustic)", "Mark Sixma", 203_000),
            youtube("Mark Sixma - Million Miles (cover)", "Some Singer", 203_000),
            youtube("Other Artist - Million Miles", "Other Artist", 203_000),
            youtube("Mark Sixma - Million Miles", "Armada Music TV", 230_000),
            youtube("Mark Sixma - Million Miles", "Armada Music TV", null),
        ).forEach { assertNull(YouTubeMirrorMatch.best(seed, listOf(it)), it.title + " / " + it.artists.single().name) }
    }

    @Test
    fun theArtistsOwnUploadBeatsALyricChannel() {
        val seed = spotify("Song", "Artist", 200_000)
        val lyric = youtube("Artist - Song (Lyrics)", "Lyric Hub", 200_000)
        val topic = youtube("Song", "Artist - Topic", 201_000)
        assertEquals(topic, YouTubeMirrorMatch.best(seed, listOf(lyric, topic)))
    }

    private class Search(val seed: Track, val results: List<Track>)

    private val searches = listOf(
        Search(spotify("Delectable", "Lindsxy Mesenburg", 174421), listOf(
            youtube("lindsxy mesenburg - delectable, lyrics & vietsub", "world of my own", 169000),
            youtube("Delectable - Lindsxy Mesenburg | Dance cover #akainote", "Akainote", 36000),
            youtube("Lindsxy Mesenburg - Delectable", "TNS RNB", 175000),
            youtube("Delectable - Lindsxy Mesenburg│CHURO CHOREOGRAPHY", "LAMF DANCE ACADEMY", 135000),
            youtube("Delectable", "Lindsxy Mesenburg - Topic", 175000),
            youtube("\"DELECTABLE\" LINDSXY MESENBURG X TBC X CHIA LING CHOREOGRAPHY X JAZZ FUNK", "The Best Crew Channel", 339000),
            youtube("Delectable - Lindsxy Mesenburg / MIMI Jazz / HURRICANES", "颶風HURRICANES", 256000),
            youtube("Delectable - Lindsxy Mesenburg | Slowed & Reverb", "Blueberry.", 218000),
            youtube("Lindsxy Mesenburg - Delectable | Choreography by Oreo | Oreo課程", "DANCE SOUL 舞魂街舞學校", 109000),
            youtube("Lindsxy Mesenburg – Delectable | R&B Slowed + Reverb + Rainy (Audio)", "R&B Nostalgia", 194000),
            youtube("Delectable", "Eliza Rose - Topic", 347000),
            youtube("lindsxy mesenburg - delectable (slowed + reverb)", "yours truly", 195000),
        )),
        Search(spotify("Summer Tights", "DPR LIVE", 214813), listOf(
            youtube("DPR LIVE - Summer Tights (OFFICIAL M/V)", "Dream Perfect Regime", 266000),
            youtube("DPR LIVE - Summer Tights || [ 가사 / 𝕃𝕪𝕣𝕚𝕔𝕤 ] 🔥🔥", "ONG", 215000),
            youtube("DPR LIVE - Summer Tights [Colour Coded Lyrics Han/Rom/Eng]", "Random Fangirl", 218000),
            youtube("dpr live - ❛summer tights❜ | sub español + ENG SUB", "; ahgasexuniverse⁷ ", 215000),
            youtube("난 너의 여름 타이즈에 빠졌어 : DPR LIVE - Summer Tights [가사/해석/lyrics]", "플뮤", 235000),
            youtube("DPR LIVE - summer tights (sub español) (ft DPR IAN) MV", "LOLIANA", 266000),
            youtube("230205 DPR LIVE - Summer Tights | THE REGIME TOUR FINALE IN SEOUL [4K]", "Doingsth", 216000),
            youtube("[230204] DPR LIVE(디피알 라이브) - Summer Tights :: The Regime Tour Finale in Seoul", "BEKKI", 215000),
            youtube("DPR LIVE - Summer Tights (subtitulada al español)", "heesubs.", 216000),
            youtube("[1 hour] DPR LIVE - Summer Tights (IITE COOL)", "lh", 3811000),
            youtube("[220612] DPR LIVE(디피알 라이브) - Summer Tights :: 청춘페스티벌 2022", "BEKKI", 212000),
            youtube("First Time Listening To DPR LIVE! (Summer Tights)", "Sebastine", 498000),
        )),
        Search(spotify("More Than A Feeling", "Declan J Donovan", 167096), listOf(
            youtube("More Than A Feeling", "Declan J Donovan - Topic", 168000),
            youtube("Declan J Donovan - More Than A Feeling (Lyrics)", "BangersOnly", 168000),
            youtube("declan j. donovan  ✨ more than a feeling ✨ ~ lyrics", "loveeeeee songs", 168000),
            youtube("More Than A Feeling (Wedding Version)", "Declan J Donovan - Topic", 181000),
            youtube("Declan J Donovan - More Than A Feeling", "Cakes & Eclairs", 167000),
            youtube("Boston - More Than a Feeling (Official HD Video)", "BostonVEVO", 217000),
            youtube("Declan J Donovan - More Than A Feeling (Lyrics)", "KHB", 168000),
            youtube("Declan J Donovan - More Than A Feeling (Official Audio)", "Top Music Archive", 169000),
            youtube("Declan J Donovan - More Than A Feeling (Lyrics)", "Justified Melody", 168000),
            youtube("declan j donovan ✨ more than a feeling (wedding version) ✨ ~ lyrics", "loveeeeee songs", 181000),
            youtube("Declan J Donovan - More Than A Feeling // sub español", "Mpw music", 168000),
            youtube("declan j donovan - more than a feeling (lyrics)", "deeper blue ", 45000),
        )),
        Search(spotify("can I call you back?", "shy martin", 153058), listOf(
            youtube("SHY Martin - can I call you back? (Official Lyric Video)", "shy martin", 158000),
            youtube("SHY Martin - can I call you back? (Lyric Video)", "Love Life Lyrics", 187000),
            youtube("Shy Martin - can I call you back? (Lyrics)", "WaveMusic", 154000),
            youtube("SHY Martin - can I call you back (Lyric Video)", "Tyler Cole", 152000),
            youtube("can I call you back? - SHY Martin (Sub. Español)", "𝑮𝒂𝒃𝒓𝒊𝒆𝒍𝒂 𝑨𝒏𝒆𝒍𝒊𝒔𝒆", 158000),
            youtube("SHY Martin - Can I Call You Back? (Lyrics)", "Cherryberry", 154000),
            youtube("Shy Martin - Can I Call You Back // Español", "stardust", 174000),
            youtube("SHY Martin - Can I Call You Back? (Lyrics)", "Extra Vibe", 208000),
            youtube("Can I Call You Back - Shy Martin | Traduction Française", "My Little Sekai", 149000),
            youtube("SHY Martin - Can I Call You Back? (Lyrics)", "Srap Music", 148000),
            youtube("Shy Martin- Can I call you back?🎵🎵(lyrics)|Lyrics for You", "Lyrics for You", 156000),
            youtube("SHY Martin - Can I Call You Back? (Lyrics)", "Extra Vibe", 154000),
        )),
        Search(spotify("Arlo", "Micah Yoo", 325384), listOf(
            youtube("Arlo", "Micah Yoo - Topic", 326000),
            youtube("With You", "Micah Yoo - Topic", 254000),
            youtube("Micah Yoo - Staycation (feat. Skim.Prod)", "From Me, to Yoo", 182000),
            youtube("Yellow", "Micah Yoo - Topic", 187000),
            youtube("Half Life", "Micah Yoo - Topic", 238000),
            youtube("It's Just Not That Deep", "Micah Yoo - Topic", 196000),
            youtube("Eat Your Vegetables 😡", "Nikocado Avocado", 9000),
            youtube("a not so stereotypical college vlog", "d i l l e n", 337000),
        )),
        Search(spotify("GASSHOW", "illion", 184346), listOf(
            youtube("GASSHOW", "illion - Topic", 185000),
            youtube("【MV】GASSHOW / illion       歌詞付き", "おとーふ", 178000),
            youtube("illion GASSHOW @O2 Shepherd's Bush Empire, London, UK", "illionofficial", 203000),
            youtube("【English lyrics】 illion - GASSHOW  歌詞付き", "DNSりふれくしょん", 186000),
            youtube("【アカペラ】GASSHOW - illion 歌ってみた covered by Rabbit Cat", "Rabbit Cat【ラビットキャット】", 192000),
            youtube("【マッシュアップ】\"GASSHOW / illion\" × \"すずめ feat.十明 / RADWIMPS\"", "WHITEBOX", 169000),
            youtube("GASSHOW/illion", "SASARA TABARA", 185000),
            youtube("【GASSHOW/illion】covered by WHITEBOX", "WHITEBOX", 173000),
            youtube("【AMV/MAD】すずめの戸締まり×GASSHOW【illion】【セリフ入り】", "mignico", 222000),
            youtube("' GASSHOW / illion ' - COVER by ココル原人 ｜Cocolu Genjin", "タイココちゃんねる", 185000),
            youtube("【GASSHOW / illion】  cover - IyamA", "IyamA", 189000),
            youtube("GASSHOW  (합장) - illion 【가사 | 독음 | Lyrics】", "종따에요 (エヨ)", 180000),
        )),
        Search(spotify("BETTER", "Dominic Chin", 199594), listOf(
            youtube("Dominic Chin - BETTER (Official Music Video)", "Umami Records", 215000),
            youtube("\"아 진짜 이 노래 너무 달달한거 아니냐고 😣😣\" Dominic Chin - BETTER [가사해석/번역/Lyrics]", "JJABJJAB MUSIC", 203000),
            youtube("Dominic Chin - BETTER (Official Audio)", "Umami Records", 206000),
            youtube("BETTER by Dominic Chin", "Dominic Chin", 217000),
            youtube("Dominic Chin - Better [가사해석/번역]", "해능 Hongchayang", 202000),
            youtube("[THAISUB] Dominic Chin - Better แปลเพลง", "dnt fall in love", 200000),
            youtube("[가사해석] “너랑 있으면 너무 행복해🤎” Dominic Chin - BETTER", "싹싹", 198000),
            youtube("洋楽歌詞和訳＊better - Dominic Chin", "Ordinary girl ", 201000),
            youtube("[VIETSUB] Dominic Chin - Better", "Lazy. sunday", 200000),
            youtube("Re-License To Cry: \"better\" by Dominic Chin & Sherman Zhuo", "Dominic Chin", 219000),
            youtube("BETTER - DOMINIC CHIN (가사해석 / lyrics)", "I AMA", 56000),
            youtube("Dominic Chin: BETTER (Audio)", "Cadince MasterDrop 9837", 200000),
        )),
        Search(spotify("Million Miles", "Mark Sixma", 202968), listOf(
            youtube("Mark Sixma - Million Miles (Official Lyric Video)", "Armada Music TV", 208000),
            youtube("Mark Sixma - Million Miles", "Armada Music TV", 203000),
            youtube("Mark Sixma - Million Miles (Mark Sixma Club Mix)", "A State Of Trance", 187000),
            youtube("Mark Sixma - Million Miles (Lyrics)", "YARDIE NETWORK", 203000),
            youtube("Mark Sixma - Million Miles (Sub Español/Lyric)", "Infinity Music", 201000),
            youtube("Million Miles (Extended Mix)", "M6 - Topic", 284000),
            youtube("Mark Sixma-million miles", "RÁDIO ÉUSLI", 208000),
            youtube("Mark Sixma - Million Miles (8D)", "Amazing 8D", 204000),
            youtube("Mark Sixma - Million Miles", "Thrilling Music", 204000),
            youtube("Mark Sixma - Million Miles (Kaidro Remix)", "Armada Trice", 205000),
            youtube("The World of Six. Vol. 3: Passion (Mark Sixma - Million Miles)", "Mark Sixma", 134000),
            youtube("Mark Sixma - Million Miles (Mark Sixma Extended Club Mix)", "Aphelion Music", 255000),
        )),
    )

    private fun spotify(title: String, artist: String, durationMs: Long) =
        Track("spotify:$title", title, listOf(ArtistRef("spotify-artist:$artist", artist)), durationMs = durationMs)

    private fun youtube(title: String, channel: String, durationMs: Long?) =
        Track("yt:$title:$channel:$durationMs", title, listOf(ArtistRef("yt-channel:$channel", channel)), durationMs = durationMs)
}
