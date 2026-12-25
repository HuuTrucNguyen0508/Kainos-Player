package com.universalmusic.player.domain.radio

import com.universalmusic.player.data.feature.TrackFeatures
import com.universalmusic.player.domain.matching.DuplicateTracks
import com.universalmusic.player.domain.model.Track

/**
 * Songs the listener already knows that belong near the seed: by the same people, of the same
 * genre, or by artists the services named for that seed. Only 2 to 3 % of what the services suggest
 * is music the listener has, so without this lane a station of familiar songs would run dry.
 */
class LibrarySource(private val library: suspend () -> RadioLibrary) : OwnMusicSource {
    override val lane = RadioLane.LIBRARY

    override suspend fun similarTo(seed: Track): List<RadioCandidate> =
        similarTo(seed, OwnMusic(library(), SongIdentities.Shared))

    override fun similarTo(seed: Track, music: OwnMusic, relatedArtists: List<String>): List<RadioCandidate> {
        val identity = music.identity(seed)
        val copies = music.copiesOf(seed)
        val own = copies.mapTo(hashSetOf(seed.canonicalId)) { it.track.canonicalId }
        val seedPeople = copies.flatMapTo(HashSet(identity.credits)) { it.identity.credits }
        val albumArtists = copies.flatMapTo(hashSetOf()) { it.albumArtists }
        val genres = seedGenres(music, copies, identity.lead)
        val related = relatedArtists.mapNotNull(DuplicateTracks::artistKey).distinct()
            .withIndex().associate { (rank, artist) -> artist to RELATED / (1 + RELATED_DECAY * rank) }
        val sound = music.featuresOf(seed)
        val spedUp = isSpedUp(seed)

        val linked = music.songs
            .filter { it.track.canonicalId !in own }
            .mapNotNull { song ->
                val credits = song.identity.credits
                val people = listOf(
                    if (song.identity.lead != null && song.identity.lead == identity.lead) SAME_LEAD else 0.0,
                    if (credits.any { it in seedPeople }) SAME_GUEST else 0.0,
                    if (song.albumArtists.any { it in albumArtists || it in seedPeople } || credits.any { it in albumArtists }) SAME_ALBUM_ARTIST else 0.0,
                    credits.maxOfOrNull { related[it] ?: 0.0 } ?: 0.0,
                    // Often the only thing known about such a file, and exactly what its listener is after.
                    if (spedUp && isSpedUp(song.track)) NIGHTCORE else 0.0,
                ).max()
                val genre = song.genres.filter { it in genres }.maxOfOrNull { GENRE * (music.genreRarity[it] ?: 0.0) } ?: 0.0
                if (people + genre <= 0.0) null
                else Link(song, byPeople = people > 0, people + genre + tieBreak(seed, song, sound, music))
            }
            .sortedByDescending { it.strength }
        val (byPeople, byGenre) = linked.partition { it.byPeople }
        // "Pop" alone is a thin link: it completes a short list and never pads a good one.
        return (byPeople + byGenre.take((GENRE_FILLS_TO - byPeople.size).coerceAtLeast(0)))
            .take(LIMIT)
            .map { it.song.asCandidate() }
    }

    private class Link(val song: OwnSong, val byPeople: Boolean, val strength: Double)

    /** A streamed seed carries no genre, but the listener's files by the same artist may. */
    private fun seedGenres(music: OwnMusic, copies: List<OwnSong>, lead: String?): Set<String> =
        copies.flatMapTo(hashSetOf()) { it.genres }.ifEmpty {
            if (lead == null) emptySet() else music.songs.filter { it.identity.lead == lead }.flatMapTo(hashSetOf()) { it.genres }
        }

    /** Below any real link: sound where both were analysed, then a stable shuffle, so A to C never wins by name. */
    private fun tieBreak(seed: Track, song: OwnSong, sound: TrackFeatures?, music: OwnMusic): Double {
        val shuffle = SHUFFLE * ((seed.canonicalId.hashCode() * 31 + song.track.canonicalId.hashCode()).mod(1000) / 1000.0)
        val features = sound?.let { music.library.features(song.track) } ?: return shuffle
        return SOUND / (1 + music.soundSpace.distance(sound, features)) + shuffle
    }

    private companion object {
        const val LIMIT = 80
        const val GENRE_FILLS_TO = 20
        const val SAME_LEAD = 3.0
        const val SAME_GUEST = 2.5
        const val SAME_ALBUM_ARTIST = 2.3
        const val RELATED = 2.2
        const val NIGHTCORE = 2.0
        const val RELATED_DECAY = 0.04
        const val GENRE = 1.0
        const val SOUND = 0.4
        const val SHUFFLE = 0.02
    }
}
