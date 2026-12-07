package com.universalmusic.player.domain.mix

import com.universalmusic.player.data.history.Listen
import com.universalmusic.player.data.history.ListenLog
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val DAY = 24L * 60 * 60 * 1000

class SmartMixesSizeTest {
    /**
     * A heavy library: 3,000 liked songs, 600 local files, 300 hearts and a year of listening at
     * 40 songs a day (14,600 events over 3,000+ tracks), built on the JVM. Reports the median of
     * seven builds after three warm-ups.
     */
    @Test
    fun aYearOfHistoryAndThousandsOfLikedSongsBuildsInBoundedTime() {
        val random = Random(7)
        val local = List(600) { mixTrack("local:f$it", "Local ${it % 60}", genre = listOf("Rock", "Jazz", "Ambient", "Hip-Hop", "Folk")[it % 5]) }
        val liked = List(3_000) { mixTrack("spotify:l$it", "Streamed ${(it / 4) % 600}", title = "Liked $it") }
        val catalog = local + liked
        val now = 20_000 * DAY
        val listens = ArrayList<Listen>()
        for (day in 365 downTo 1) {
            var at = now - day * DAY + 18 * 60 * 60 * 1000L
            repeat(4) {
                // Each session stays near one corner of the catalog, as real evenings do.
                val corner = random.nextInt(catalog.size)
                repeat(10) {
                    val track = catalog[(corner + random.nextInt(40)) % catalog.size]
                    val listened = if (random.nextInt(6) == 0) 8_000L else 200_000L
                    listens += Listen(track.canonicalId, at, listened, completed = listened == 200_000L)
                    at += listened + 5_000
                }
                at += 2 * 60 * 60 * 1000L
            }
        }
        val played = listens.mapTo(HashSet()) { it.canonicalId }
        val library = MixLibrary(
            local = local,
            favorites = catalog.shuffled(random).take(300).mapTo(HashSet()) { it.canonicalId },
            remembered = emptyList(),
            liked = liked,
            history = ListenLog(listens, catalog.filter { it.canonicalId in played }),
        )

        repeat(3) { buildSmartMixes(library, now, 20_000) }
        val times = List(7) {
            val start = System.nanoTime()
            val mixes = buildSmartMixes(library, now, 20_000)
            val ms = (System.nanoTime() - start) / 1_000_000.0
            assertEquals(MIX_LIMIT, mixes.size)
            ms
        }.sorted()
        val median = times[times.size / 2]
        println("SMART_MIX_BUILD events=${listens.size} liked=${liked.size} local=${local.size} median_ms=${"%.1f".format(median)} all_ms=${times.map { "%.1f".format(it) }}")
        assertTrue(median < 1_000, "median $median ms")
    }
}
