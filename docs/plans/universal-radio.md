# Universal Radio (Wave 1)

Owner decision 2026-12-25: radio may cross sources. Songs come from local files, Spotify or YouTube, whichever holds the song, and the offline requirement no longer rules out online metadata services. The owner mostly listens on the phone, so every part must work there first, on mobile data, with the PC off.

Wave 1 is P0 (coverage benchmark, done), A1 (foundations), A2 (Universal Radio), A3 (dials, steering, reasons), B1 (track analysis), B2 (waveform seek bar) and C1 (session rewind).

## P0: what the benchmark found (2026-12-25)

100 seeds drawn from the phone's own play history, weighted by plays: 45 tagged local files, 20 badly tagged local files, 33 Spotify songs, 2 YouTube songs.

| Lane | Knows the seed's neighbours | 20 or more neighbours |
| --- | --- | --- |
| ListenBrainz similar recordings | 25 | 14 |
| ListenBrainz artist radio | 65 | 49 |
| Deezer artist radio | 78 | 70 |
| YouTube Music radio (`RDAMVM`) | 79 | 79 |
| Any of similar recordings, Deezer, YouTube Music | 91 | not measured |

- An uncertain ListenBrainz result was rerun serially: 41 of 41 empty seeds stayed empty, with no HTTP errors.
- 357 of 525 vault files carry an ISRC. Deezer resolved 50 of 50 sampled ISRCs to the right song.
- ListenBrainz Labs maps 45 of 100 YouTube Music suggestions, 41 of 100 Deezer ones and 75 of 100 of its own to a Spotify id, without Spotify's Web API.
- Only 2 to 3 % of suggestions are songs the owner has as a file, so the listener's own music needs a lane of its own.
- Spotify's own radio was not in the benchmark: it needs the signed-in receiver.
- Every service above answers without a key or account.

So ListenBrainz is one weak vote, not the base; YouTube Music, Deezer and Spotify radio carry the station; and the nine seeds nobody knows fall back to sound similarity.

## Rules

- `SourceRadio` stays exactly as it is for Search. Universal Radio is a sibling `QueueContinuation`.
- Never write to Spotify Liked. Never store stream URLs. Never send listening history anywhere; lookups carry only a song's title, artist and ISRC.
- Requests use the generic user agent `MusicRadio/1.0`.
- Spotify's Web API search is the last resort for finding a copy, and one 429 closes it for the batch.
- One failing lane never fails a batch. A batch throws only when no lane answered and nothing local fits; the session then keeps the station and asks again at the next song.
- A mismatched song is worse than a missing one: a finder accepts a copy only through `DuplicateTracks`/`TrackMatcher` rules (title, lead artist, version words, duration when known).

## The station (`radio` module, package `domain.radio`)

`UniversalRadio(spec, sources, finders, library, clock, random) : QueueContinuation`.

1. **Seeds.** The spec's 1 to 5 seeds, plus up to 5 liked station songs. A batch asks for at most 3 seeds: always one original, then the newest liked. Originals hold at least 60 % of the total seed weight, so the station cannot drift away.
2. **Suggest.** All lanes in parallel, each with a deadline (8 s). Answers are kept for the station's life, so a second batch usually needs no network.
3. **Fuse.** Weighted reciprocal rank fusion, `weight / (60 + rank)`, summed over lanes and seeds. A song is one recording key (`DuplicateTracks.key`, or folded title and lead artist). Lane weights: Spotify 1.0, YouTube 1.0, Deezer 0.7, ListenBrainz 0.5, sound 0.6 (1.0 when no online lane answered), library 0.8.
4. **Dials.** *Distance* scales the lanes and the depth sampled: Close favours top ranks and agreement between lanes, Far flattens rank and samples deeper. *Familiarity* sets the share of known songs: Mine 100 %, Mixed about 40 %, New 0 % (known means a file, a like, a heart or a counted play). Mine never streams a song the listener does not know.
5. **Choose.** Sample without replacement by score, drop anything already played, keep one song per lead artist within any 4 in a row, and rest songs played in the last 4 hours.
6. **Find a copy.** Local file, then Spotify, then YouTube, for only as many songs as the batch needs. A candidate that already has a playable copy keeps it as the last resort.
7. **Batch.** 3 songs, asked for when 2 or fewer remain, so a reaction is heard within a few songs.

`steer(event)`: Next within 30 s multiplies the weight of each of that song's paths by 0.6 (floor 0.1). A finish multiplies by 1.1 (cap 1.5). A heart multiplies by 1.3 (cap 1.5) and adds the song to `liked`. Nothing else steers: a failure, a stop or picking another song says nothing about taste.

Changing a dial drops the station's own songs that have not played yet and asks again. Songs the listener queued stay.

## Track analysis (B1, B2)

`LocalFeaturePass` runs after the EQ pass, only where ffmpeg exists (the PC and the server hub). One full decode per file to mono 22,050 Hz float gives tempo, energy, dynamics, onset rate, the 10-band octave spectrum and the 64-bar waveform; ffprobe gives the ISRC. Results reach the phone on `/kainos-sync/v3/features`, matched like EQ. A phone without the data shows the ordinary seek bar and skips the sound lane.

## Rewind (C1)

`listeningSittings(log)` splits `play_event` at gaps over 30 minutes. A sitting needs 3 counted songs. Opening one shows its songs in order; it can be loaded as a paused queue, saved as a playlist, or used to start a station from up to 5 of its songs.

## Lanes and file ownership

| Lane | Owns |
| --- | --- |
| Engine | `radio/` except `domain/radio/source/` |
| Sources | `radio/**/domain/radio/source/`, `provider/youtube` music catalogue, `DbRadioLookupCache` |
| Session | `core/playback`, `ListenTracker` end reasons, station persistence, `core/model/**/domain/history` sittings |
| Analysis | `provider/local` feature pass, `core/data` feature store and repository, `FeatureSync`, `sync` route |
| Interface | `shared/**/ui` |
| Integration | `AppContainer`, docs, the end-to-end harness |

## Not in Wave 1

Bridges, credits radio, album rescue, scrobbling, history sync, output EQ. Android's Spotify player owns its own audio track, so extra DSP would switch on and off inside one station; it waits for one audio path.
