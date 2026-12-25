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
- One failing lane never fails a batch. An empty batch means the station is finished, so it is returned only when every lane and finder really answered. If the batch is empty and any of them failed, timed out or was skipped for its budget, it throws: the session keeps the station and asks again.
- A mismatched song is worse than a missing one. `RecordingMatch` is the only test, for joining suggestions and for accepting a copy; never `TrackMatcher`, which accepts another edition with the same album name.
- Lookups are bounded. One batch may spend at most 12 finder calls and 10 s finding copies; past that it returns the one or two songs it has. The same question asked twice at once is one request. Only a definite "not found" is cached as a miss, never a failure or a timeout.
- Spotify traffic is bounded too. Radio playlists for a station read at most 12 tracks' metadata per seed, one seed at a time (Search radio keeps its own limit). A `Retry-After` from the Web API is shared by every optional call, which checks it before sending.

## The station (`radio` module, package `domain.radio`)

`UniversalRadio(spec, sources, finders, library, clock, random) : QueueContinuation`.

Numbers below come from a simulation over the 100 benchmark seeds (Gemini review, 2026-12-25). The first draft (`k = 60`, sampling in proportion to the score) took only 17 % of the first 12 songs from the ten best suggestions, and let two rank-35 votes beat one rank-1 vote.

1. **Seeds.** The spec's 1 to 5 seeds, plus up to 5 hearted station songs. A batch asks for at most 3 seeds: two originals when there are two (rotating through all of them), then the newest hearted. Originals hold at least 60 % of the seed weight, measured after steering is applied. When fewer than 12 unplayed suggestions remain, the last finished station song joins as a temporary seed at no more than 25 %, or the newest station song in the queue when none has finished. Up to three such songs are asked before a station ends, so a seed with three neighbours still leads somewhere. A song every provider has said it does not have no longer counts as a suggestion.
2. **Know the seed.** A lane looks a seed up only by ISRC or by a result that passes `RecordingMatch` with it. An acoustic take is not the studio song. A seed without an artist is read as "Artist - Title" when it has that shape, and is otherwise not looked up by title alone: a guess turns the whole station into something else. Three looser readings exist, for a seed only and never for a copy to play. A listing with the same title and length counts when it shares any credit with the file ("Minase" against "Wuthering Waves, Minase"), or when the two artist names are in different scripts ("Hoshimachi Suisei" against "星街すいせい"). An untagged file with at least three words left after "nightcore", "lyrics" and the like is searched by its name, and a result counts when its title and its artist both appear in that name.
3. **Suggest.** All lanes in parallel, each with a deadline (8 s). Answers are kept for the station's life, so a second batch usually needs no network. Once 20 suggestions are in, a batch waits only 1.5 s more for the lanes still out; their answers go on arriving (30 s at most) and count for the next batch.
4. **Clean.** Junk goes before ranks are counted (below).
5. **Fuse.** Weighted reciprocal rank fusion, `weight / (k + rank)`, summed over lanes and seeds. One song is one `RecordingMatch.key`, split where known lengths conflict. Lane weights: Spotify 1.0, YouTube 1.0, ListenBrainz 0.85 (rare, but the most precise), library 0.8, sound 0.6 (1.0 when no online lane answered), Deezer 0.55 (it knows the artist, not the song). Within a lane, the m-th further song by one lead artist counts `1 / (1 + 0.5 m)`. Deezer gives at most 2 songs by the seed's own artist (1 on Far), and nothing when it returned fewer than 5 songs all by that artist, unless no other lane answered.
6. **Distance.** Songs are drawn without replacement with probability proportional to `score ^ gamma`:

   | Dial | k | Depth (Deezer) | gamma | Seed artist factor |
   | --- | --- | --- | --- | --- |
   | Close | 12 | 15 (12) | 2.5 | 1.0 |
   | Balanced | 20 | 30 (20) | 1.8 | 0.85 |
   | Far | 35 | 50 (35) | 1.0 | 0.5 |

   Depth widens by itself when the pool runs dry.
7. **Familiarity.** The pool is split into known and unknown (known means a file, a like, a heart or a counted play). Mine draws only known songs, New only unknown ones, and Mixed keeps a running 40 % known, since only 2 to 3 % of online suggestions are owned. A side that runs out lends its place in Mixed, never in Mine or New. When Mine or New has nothing left, the station stays attached and the footer says so, because another setting may still have songs. Known songs still need a link to a seed: artist, genre or sound.
8. **Choose.** Drop anything already played, keep one song per lead artist within any 4 in a row, and rest songs played in the last 4 hours.
9. **Find a copy.** Local file, then Spotify, then YouTube, for only as many songs as the batch needs. A candidate that already has a playable copy keeps it as the last resort. When more than one copy is already verified, the queued track carries all of them in `sources` (best first), so a Spotify outage falls back instead of pausing; no extra lookup is made only for that. A provider the listener has forced in settings limits which copies count.
10. **Batch.** 3 songs, asked for when 2 or fewer remain, so a reaction is heard within a few songs.

### Junk

The listener loves Nightcore, so it is never junk. Always dropped: slowed or reverbed versions, 8D/16D/360 audio, bass-boosted uploads, loops, hour mixes, full albums and compilations, songs under 45 s, and songs over 15 minutes unless a seed runs over 12. Dropped unless a seed is one: sped-up versions (a Nightcore seed counts), karaoke, off-vocal and instrumental *versions* (a note after the title; an instrumental soundtrack has no such note and stays). The seeds themselves and their re-uploads under another version note are dropped too. Patterns must not catch real titles such as "Best of You", "Best of Me" or "Loop". For a Nightcore seed, prefer versions like it.

### Steering

A reason records the real (lane, seed) pairs behind a song, and steering touches only those. Next within 30 s multiplies their weight by 0.72, a finish by 1.06, a heart by 1.25, within 0.25 to 1.6. After every station song all weights move 5 % of the way back to 1. (With the draft's 0.6 and 1.1, a normal 20 % skip rate sank the best lane below the worst in 42 % of simulated two-hour sessions.) A heart also adds the song to `liked`. A quick skip halves that lead artist's chance for the next 8 songs, never a ban. Two quick skips in a row ask the session to refresh the station: `steer` returns true, and the songs it queued but nobody heard are chosen again.

Nothing else steers: a failure, a stop or picking another song says nothing about taste. The cause comes from the session's explicit end reason, never from the position (a seek near the end followed by Next is a skip). Only a heart tapped on this device steers; one arriving by Home sync does not.

Changing a dial drops the station's own songs that have not played yet and asks again. Songs the listener queued stay.

### In the session

- Every refill carries the station's revision. A dial change or refresh raises it; an answer for an older revision is dropped whole, queue entries and bookkeeping together. Before appending, the live tail is read again, so a song the listener just queued is not added twice.
- When the queue runs out during a refill, playback waits for the refill that is current then, not the one that was running when it ran out: replacing a refill must not wake the waiter into stopping. Pause and Stop end the wait.
- Next stays available (Android included) while a station is attached, even with nothing queued; pressed there, it asks the station again at once.
- A removed successor must never be heard. Dropping it invalidates the prepared item, and if the engine has already crossed into it, that playback stops before the session waits for a replacement.
- A pause that reaches the player without the session (Android's notification, a headset, a lost audio focus) ends the wait like the app's own Pause.
- A failed batch is asked for again after 5, 15 and then every 60 seconds, only while something plays; otherwise when playback goes on.
- Under Repeat All no gapless loop is prepared while a batch is on its way.
- A station whose last song ended during an outage remembers that across a restart, so Play goes on instead of replaying it.
- Undo after Clear upcoming must not bring back songs from an older dial setting: refreshing the station prunes its own entries, by queue entry id, from the undo copy too.
- The spec is saved in the same commit as the queue. A change of dials or steering alone is saved at once.

## Track analysis (B1, B2)

`LocalFeaturePass` runs after the EQ pass, only where ffmpeg exists (the PC and the server hub). One full decode per file to mono 22,050 Hz float gives tempo, energy, dynamics, onset rate, the 10-band octave spectrum and the 64-bar waveform; ffprobe gives the ISRC. Results reach the phone on `/kainos-sync/v3/features`, matched by content key; by file name alone only when the lengths agree within a second and the titles match, since an ISRC or waveform from another version would send the station the wrong way (EQ is more lenient on purpose). A phone without the data shows the ordinary seek bar and skips the sound lane.

## Rewind (C1)

`listeningSittings(log)` splits `play_event` at gaps over 30 minutes. A sitting needs 3 counted songs. Opening one shows its songs in order; it can be loaded as a paused queue, saved as a playlist, or used to start a station from up to 5 of its songs.

## Lanes and file ownership

| Lane | Owns |
| --- | --- |
| Engine | `radio/` except `domain/radio/source/` |
| Sources | `radio/**/domain/radio/source/`, `provider/youtube` music catalogue, `provider/spotify` radio limit and shared `Retry-After`, `DbRadioLookupCache` |
| Session | `core/playback`, `ListenTracker` end reasons, station persistence, `core/model/**/domain/history` sittings |
| Analysis | `provider/local` feature pass, `core/data` feature store and repository, `FeatureSync`, `sync` route |
| Interface | `shared/**/ui` |
| Integration | `AppContainer`, docs, the end-to-end harness |

## Not in Wave 1

Bridges, credits radio, album rescue, scrobbling, history sync, output EQ. Android's Spotify player owns its own audio track, so extra DSP would switch on and off inside one station; it waits for one audio path.
