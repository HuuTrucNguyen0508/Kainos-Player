# Keep playback continuous on Android

Lift the mini cover into Now Playing, reverse the drag without losing Library scroll, and move a song under the finger. Give each skin readable phone type. Keep desktop docking, shortcuts and skin character. Test the optimized APK throughout. Change the published asset only after the owner accepts the integrated build on the Poco F7 Ultra.

**Landing order** 1 → 5A → 2C → 4 → 2A → 2B → 3A → 3B → 3C → 5B.

## Dependencies and worktrees

Branch each PR from main after its listed predecessors land. Each row reserves the files below and the tests named in its checklist. Use separate worktrees for **2C and 4**, then **2B and 3A**. 3B can continue alongside 2B. Serialize Gradle runs and phone updates. Recheck the integrated result in 5B.

| PR | Wait for | Files owned |
| --- | --- | --- |
| 5A | 1 | Android release gate and Python tests |
| 2C | 5A | Components, AlbumLight, NowPlayingArtwork |
| 4 | 5A | Skin, Theme, Skin.android, Android fonts and raw resources |
| 2A | 2C, 4 | App, PlayerSheet, PlayerSheetState, GestureMotion, PlatformBackHandler on all targets, Components, NowPlayingScreen, NowPlayingArtwork |
| 2B | 2A | App, NavigationMotion, CollectionScreen, SearchScreen, LibraryScreen, SettingsDevicesSection |
| 3A | 2A | PlayerSheet, Components, NowPlayingTransport, NowPlayingProgress, NowPlayingEqualizer, TrackActionsMenu |
| 3B | 3A | EditableTrackList, QueueScreen, QueuePresenter, TrackActionsMenu |
| 3C | 2B, 3B | CollectionScreen, CollectionPresenter |
| 5B | 3C | Release docs, project AGENTS.md, baseline and startup profiles |

PR 1 is the prerequisite. Check it with `git diff --stat 5a251b94..dbe99baa`. Its 16 files are App, Components, Navigation, Nyx, HomeSessionCard, NowPlaying{Artwork,Progress,Remote,Screen}, HomeSessionCardUiTest, MiniPlayerUiTest, NowPlayingArtworkTest, NowPlayingProgressUiTest and the theme tests or fixtures FrostTabBarTest, NyxGroundTest and PrimitiveSpecimens. Preserve the Android Nyx grid, Frost transparency, buffering controls, scoped progress, pending seek and tabular clocks. PR 1 changed no production theme file.

UI paths start at `shared/src/commonMain/kotlin/com/universalmusic/player/ui/`. A and J mean `androidMain` and `jvmMain`. N means `screens/nowplaying/`. Tests use the corresponding UI path in `commonTest` for state and `jvmTest` for Compose.

## Evidence to collect

- Read `~/.claude/plugins/marketplaces/claude-plugins-official/plugins/frontend-design/skills/frontend-design/SKILL.md` and `~/.claude/skills/ui-android/SKILL.md` before UI work. Keep skin palettes, Album Light, seek shapes, safe drawing and IME insets. Guard newer APIs on minSdk 26. Give touch controls at least 48 dp, accessible labels and keyboard alternatives.
- With JDK 17 run `./gradlew :shared:jvmTest :androidApp:lintDebug :androidApp:assembleOptimized` for each UI PR. Record main and head SHAs, device, build code, APK hash, skin, settings, steps, results and local evidence paths. Leave unavailable checks open. **2C, 4, 2A, 2B, 3A, 3B and 3C** require owner review on optimized before merge. **5B** requires acceptance of its exact bytes.
- For desktop checks package with `./gradlew :desktopApp:createDistributable`. Drive the JVM with XTEST on a private display using `scripts/perf/private_xvfb.py`, `~/.local/share/kainos-player/Xvfb`, software Skiko, isolated data, hub port and instance, and silent fixtures. Retain the log and x11grab recording. Stop private processes afterward. Keep the owner's seat untouched.

### Update the Poco without losing data

Use normal `:androidApp:assembleOptimized` for **every** Android review, baseline and probe. It runs R8 and resource shrinking. Omit `-PandroidTestTarget=optimized`. That test build adds keeps and overwrites the same output. Save the normal APK and mapping before instrumentation. Use only an authorized disposable emulator for the gate and profile generation. Name each device and ID before an authorized install. The owner drives the Poco. Never uninstall, clear phone data or use `-d`.

1. Read the installed `versionCode` with `adb -s "$serial" shell dumpsys package com.universalmusic.player`. Pull its `base.apk` from `adb -s "$serial" shell pm path com.universalmusic.player`. Before each install, compare package and full signer SHA-256 using `aapt2 dump badging` and `apksigner verify --print-certs` on both APKs. For a debug-signed install keep that exact debug certificate. Optimized defaults to it unless release signing is configured. Stop on mismatch.
2. Let `V` be the installed code. For comparison and recovery require the same schema as `V / 100000` using integer division. The build uses one plus the largest migration number. Set `n=$((V % 100000 + 1))`. Require `1 <= n <= 99999` and room for all planned updates. For trunk first, then head, rebuild with `./gradlew :androidApp:assembleOptimized -PkainosVersionCode="$n"`. Reread V before each build. Check the resulting code equals `schema * 100000 + n` and exceeds V. Stop on exhaustion or schema drift. See `build-logic/src/main/kotlin/KainosVersion.kt:10-14`.
3. Save `androidApp/build/outputs/apk/optimized/androidApp-optimized.apk` and its SHA-256. Set `apk` to the saved copy. For 5B pass `ORG_GRADLE_PROJECT_kainosVersionCode="$n"` to the gate if the main commit count would not advance V. Use the gate copy. Update with `adb -s "$serial" install -r "$apk"` only on explicit request. Verify installed version and pulled APK hash. Launch once, wait for ProfileInstaller and run `adb -s "$serial" shell cmd package compile -m speed-profile -f com.universalmusic.player`. Require success before warmup.

### Frame probe for 2A, 2B, 3B and 3C only

Use [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) on Android 12+. Compare optimized main first and head on the same Poco with the same skin, warm local art, paused queue, list, orientation, animation scale and fixed refresh mode. Warm each path twice. Record the active refresh mode and thermal status with `dumpsys display` and `dumpsys thermalservice` before and after each run. Discard changed conditions. Use one case per trace. Repeat only that action and its return continuously for 20 seconds, at least ten cycles. Set `serial` to the Poco ID and `run` to a unique filename stem.

```bash
trace="/data/misc/perfetto-traces/$run.pftrace"
adb -s "$serial" shell perfetto --txt -c - -o "$trace" <<'CFG'
buffers { size_kb: 32768 fill_policy: RING_BUFFER }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
duration_ms: 20000
CFG
adb -s "$serial" pull "$trace" "$run.pftrace"
trace_processor query "$run.pftrace" <<'SQL'
WITH frames AS (
  SELECT f.upid, f.surface_frame_token,
         max(CASE WHEN f.jank_type = 'None' THEN 0 ELSE 1 END) AS jank,
         max(f.jank_type IS NULL) AS unknown_type
  FROM actual_frame_timeline_slice f JOIN process p USING (upid)
  WHERE p.name = 'com.universalmusic.player' AND f.dur > 0
    AND f.surface_frame_token > 0 AND f.layer_name LIKE '%MainActivity%'
  GROUP BY f.upid, f.surface_frame_token
)
SELECT count(*) AS frames, sum(jank) AS janky, 100.0 * avg(jank) AS pct,
       sum(unknown_type) AS unknown_frames FROM frames;
SQL
```

Use the [recording CLI](https://perfetto.dev/docs/reference/perfetto-cli) and [Trace Processor](https://perfetto.dev/docs/reference/trace-processor-cli) locally. Verify the activity layer name in the trace and match its actual label on both builds. Reject lost packets, missing classifications, idle captures and runs below 200 distinct frames. Keep the trace and counts. Use five valid runs per case and build. Require the range of run percentages to be at most 2 percentage points. A wider spread is inconclusive. Cool the phone and repeat the set.

Fail if median jank exceeds 5% or rises more than 3 percentage points over the same main action. For gestures absent on main use the absolute limit alone. Keep each case separate. A missing preview on HyperOS follows the Back fallback below. These are proposed limits, with no phone data yet.

## PR 5A · Identify the optimized APK under test

- [ ] **Depends on** 1.
- [ ] **Files** `scripts/android-release-gate.py` and `scripts/tests/test_android_release_gate.py`.
- [ ] **Change** Record the saved APK path, SHA-256, full signer digest, commit, version, bytes and per-stage results in `logs/android-release-gate-<time>/summary.txt`. Verify the saved bytes before reporting. Label install-only and phone-path-only runs partial. Separate emulator success, skipped profile generation and outstanding owner checks. Extend `MANUAL` with the Poco checklist below, including QR and corrected gain expectations.
- [ ] **Visible result** The report identifies one normal optimized APK even after instrumentation rebuilds it. A partial run cannot qualify it for release.
- [ ] **Unit** Run `python3 scripts/tests/test_android_release_gate.py`. Cover signer and digest mismatch, missing stages, overwritten output, skipped checks and physical-device refusal by default.
- [ ] **Live** Run `scripts/android-release-gate.py --serial "$emulator" --skip-profile`. Match `sha256sum` and the signer against the saved copy. Verify smoke, phone paths, instrumentation and first run each report their own result. Leave committed profiles untouched.
- [ ] **Perf** N/A for report-only Python changes. Confirm the diff contains only those two scripts.

## PR 2C · Blend successful cover changes

- [ ] **Depends on** 5A.
- [ ] **Files** `components/{Components,AlbumLight}.kt`, N `NowPlayingArtwork.kt` and `PlayerArtworkTest.kt`.
- [ ] **Change** PR 1 removed both artwork keys and retains the full cover painter while loading. Extend retention to the mini cover. Fade once between successful Coil painters with `motion.effects`, including memory hits. Ignore late responses and unchanged URLs. Use the seeded tile on first load, missing art or error. Preserve large-cover `Precision.EXACT`, the shared loader, neighbor warming and list thumbnails. Replace Album Light's 700 ms tween with `motion.slowEffects`.
- [ ] **Visible result** A skip changes the glow and image without a blank frame or control shift.
- [ ] **Unit** Advance the Compose clock through warm, delayed, failed, null and reordered A → B → C responses. Check final pixels, label, bounds and zero duration.
- [ ] **Live** On Poco skip rapidly across embedded, delayed, absent and repeated art. Match final art to the notification. Repeat on desktop in side and bottom panes.
- [ ] **Perf** Count Coil requests with a recording loader on main then head for the same warm skips. Fail any extra request per cover or any retained outgoing painter after the fade.

## PR 4 · Give each skin phone typography

- [ ] **Depends on** 5A, after PR 1's theme fixtures land.
- [ ] **Files** `theme/{Skin,Theme}.kt`, A `theme/Skin.android.kt`, `shared/src/androidMain/res/{font,raw}/` and `PhoneTypographyTest.kt`.
- [ ] **Change** Pin source revisions and redistribution notices for Noto Serif headings in Folio, Google Sans Flex in Folio body and Caelestia, and Fira Sans including ExtraLight in Frost. If the sans license cannot be verified, use licensed Noto Sans and record the substitution. Add `res/raw/keep.xml` with `tools:keep="@raw/*_license"` for Rubik and all new notices.
  - Inside `KainosTheme` convert `LocalWindowInfo.current.containerSize.width` with `LocalDensity`. Include the Android width band in the token remember key. Below 1200 dp use Folio's headline, title, body and label sizes for Caelestia and Frost. Preserve weights, proportional leading, system scaling, Nyx's Rubik grid, tabular clocks, wider sizes and JVM type.
- [ ] **Visible result** Offline, Folio has serif titles and Frost has light figures. Long titles yield space to controls.
- [ ] **Unit** Check Android and JVM tokens at 839, 840, 1199 and 1200 dp and font scales 1, 1.3 and 2. Inspect the optimized resource table and extract each face and license by resource ID. Compare contents with the source files.
- [ ] **Live** On Poco rotate and switch skins offline in Home, Library, Queue and Now Playing. Check accented titles, clocks, light and dark schemes where supported, and reachable transport at 2× text. Compare `./gradlew :shared:skinGallery` with narrow and wide packaged desktop views.
- [ ] **Perf** Compare `stat -c %s` on main then head optimized APKs. Fail growth above 4 MiB.

## PR 2A · Lift the mini player into Now Playing

- [ ] **Depends on** 2C and 4.
- [ ] **Files** `App.kt`, new `PlayerSheet.kt`, `PlayerSheetState.kt` and `GestureMotion.kt`, `PlatformBackHandler.kt` and its A and J actuals, `components/Components.kt`, N `NowPlaying{Screen,Artwork}.kt`, `PlayerSheetTest.kt` and `PlayerSheetUiTest.kt`.
- [ ] **Change** Use the touch layout only on Android below `DesktopWideMinWidth`, 1200 dp. Map Narrow and Standard to the single-pane shell before the band-change effect. A 914 dp landscape phone keeps the sheet and bottom tabs. Android Wide and above keep panes. JVM keeps every existing band, including its 840 dp rail.
  - Place `PlayerSheet` above `Scaffold` in the root box, outside the Nyx slab and Frost gap. Keep `PagesOverTab` composed, Scaffold insets fixed and mini and tab space reserved. Translate the bar offscreen. Let the overlay consume its own safe insets. One measured fraction moves the cover between root bounds, centers Album Light and fades mini controls. Only the top layer takes input, focus and semantics. Dispose the full player at rest closed.
  - Route tap, play, close, island and `OPEN_NOW_PLAYING` to one target, even without mini art. Preserve remote mode. On resize or activity recreation cancel drag, invalidate old callbacks, remeasure and restore the last committed target. Map an open player into the wide pane once. Keep the queue, playback and scroll intact.
  - Use `AnchoredDraggableState` for direct vertical tracking between measured anchors. Take downward nested scroll only after details reach the top. Leave upward scroll, seek, EQ and volume to children. In `MiniPlayerBar` arbitrate the whole-card `Slip` tap against direction after slop. Exclude buttons and both `WindowInsets.systemGestures` edges. Add Previous and cover bounds callbacks. Commit left to enabled Next or right to Previous once. Cancel without a click. Keep accessible actions.
  - **For all gesture PRs** use release velocity to choose the sheet anchor and seed every settle spring, including cancellation, swipe return, row drop and Back. Derive Back velocity from timed progress. Use zero only when no velocity is available. Use a non-bouncy spring for Folio, Frost and Nyx, low bounce for Caelestia. Skins may tune damping and stiffness only. Retain skin Béziers for non-interactive transitions. At zero scale follow the finger then snap.
  - Keep plain `PlatformBackHandler` for unpreviewed targets, including folders and tab history. Add an Android `PredictiveBackHandler` adapter enabled only for the top previewable layer, initially Now Playing. Keep dialogs and the QR scanner first. Feed start, progress, cancel and commit into common state. Bind the target and a gesture epoch at start. Invalidate it on any newer intent, including reopening the same player. Cancel restores the origin. A valid completion pops once. Plain Back or an empty progress flow commits once. JVM retains Escape and the no-op adapter.
- [ ] **Visible result** Reverse a half-open drag to see the same Library row. No blank cover, inset jump or second pop.
- [ ] **Unit** Feed fake timed Back events to common state. Check stale completion after notification, cancellation, no progress, two release velocities at one offset, reversal, rotation, reduced motion and disabled Next. Verify 839, 840, 1199 and 1200 dp on both platforms. Drive Compose slop, buttons, edges and nested scroll. Assert command counts and unchanged playback identity.
- [ ] **Live** On Poco start a song halfway down Library. Half-open, reverse, open, scroll details, dismiss from the top, swipe both ways and rotate mid-drag. Test notification during Back. Where progress arrives, cancel and complete separately. **HyperOS passes with one plain pop if it emits no progress.** Record that limitation and exercise preview on a capable API 34+ emulator. On desktop cross 840 dp both ways. Check docking, Space and Escape without a restart.
- [ ] **Perf** Probe Library scroll with the bar visible on main and head. Probe sustained sheet drags and canceled mini swipes separately on head.

## PR 2B · Preview Queue and collection exits

- [ ] **Depends on** 2A.
- [ ] **Files** `App.kt`, new `NavigationMotion.kt`, `screens/collection/CollectionScreen.kt`, `screens/search/SearchScreen.kt`, `screens/library/LibraryScreen.kt`, `screens/settings/SettingsDevicesSection.kt` and `NavigationMotionTest.kt`.
- [ ] **Change** In the Android touch layout slide Queue above its actual origin with `fastSpatial`. Fade tabs with `effects` alongside the pill. Slide pages with `standard` and fade with `effects`. Mirror RTL and reverse on pop. Extend 2A's preview only to Queue and full-page collections. Route Queue before player, then page, folder, tab history and root. Keep split Search and docked Queue in place.
  - Cover first push and final pop in `PagesOverTab`, nested pages in `CollectionHost` and Search's separate branch. Key each layer by its own tab and `CollectionPage.id`. Preview without popping. On commit capture outgoing content before `CollectionStack.back()` cancels loads and pending Play. Never mount a saveable key twice. Disable outgoing input, semantics, focus and Back callbacks. Request Search focus once on explicit entry after settling. A pop, preview or cancel must never reopen the IME.
- [ ] **Visible result** Cancel keeps the current page. Commit reveals the previous page at its old scroll offset.
- [ ] **Unit** Test stale epochs, interrupted push, tab reselection, repeated references across tabs, pending Play, saved scroll, focus counts, one active tree and zero scale.
- [ ] **Live** On Poco unwind Library → artist → album → song → Queue one step at a time. Apply 2A's Back fallback. Return from a Search result with query and scroll intact and keyboard closed. Back up one Library folder. Dismiss the Settings QR scanner without leaving Settings. Exit only at root Home. On desktop check split Search, Escape and Space.
- [ ] **Perf** Probe list scrolling under the navigation chrome on both builds. Probe Queue and page Back drags separately where progress exists. Use the absolute limit for new previews. If HyperOS supplies no progress, record N/A for those traces and test animated Queue and page open-close cycles instead.

## PR 3A · Confirm intentional touches

- [ ] **Depends on** 2A.
- [ ] **Files** `PlayerSheet.kt`, `components/Components.kt`, N `NowPlaying{Transport,Progress,Equalizer}.kt`, `screens/track/TrackActionsMenu.kt` and `PlayerFeedbackTest.kt`.
- [ ] **Change** Use common `LocalHapticFeedback` at the enabled action. Use `Confirm` for transport, skip including swipe, repeat and scrub commit, `ToggleOn` or `ToggleOff` for shuffle and hearts, and `SegmentTick` for changed quantized EQ values. Limit EQ to one tick per 80 ms with no backlog. Avoid duplicate platform pulses. Use Android's system preference and desktop's silent implementation. Add no setting or platform bridge.
- [ ] **Visible result** A deliberate action has one confirmation where supported. Holding a slider still stays quiet.
- [ ] **Unit** Inject a recorder and fake clock. Require one event per enabled action, one per completed scrub, and zero on duplicate callbacks, cancellation, disabled controls, external commands, restore or automatic advance.
- [ ] **Live** On Poco compare system touch feedback off and on for play, both heart paths, a long scrub and EQ changes. Check silence when disabled and on unattended advance. Desktop live N/A.
- [ ] **Perf** Record main's event count first. Replay rapid EQ changes on head. Fail any pair less than 80 ms apart, repeated-value pulse or delayed burst.

## PR 3B · Keep a Queue entry under the finger

- [ ] **Depends on** 3A.
- [ ] **Files** New `components/EditableTrackList.kt`, `screens/queue/{QueueScreen,QueuePresenter}.kt`, `screens/track/TrackActionsMenu.kt`, `screens/QueuePresenterTest.kt` and `QueueGesturesTest.kt`.
- [ ] **Change** Use one dense phone row with a trailing handle. Provide an opt-in trailing handle after the menu in `ActionTrackRow`. Give each a 48 dp target on editable phone rows in place of the shared 40 dp override. Put Move up, Move down and Remove in the menu and TalkBack actions. Start handle drag on down without long press. Preserve desktop mouse and keyboard paths.
  - Build one keyed list of section headers and songs. Map `QueueItem.id` to lazy index for initial `scrollToItem` and to playback position for moves. Exclude Played, Now playing, Up next, Clear upcoming and the radio footer from hit testing. Keep current visible even with headers and shuffle.
  - Preview locally across measured song midpoints. Follow the pointer through edge autoscroll. Use spring placement with `animateItem()` for neighbors and direct offsets for the held row. Pulse once on pickup and once per slot change. Stop scrolling on cancel, drop or disposal. Recheck source and destination IDs in effective order. Cancel stale edits. Commit one `QueuePresenter.move(id, steps)` on changed drop.
  - Lock end-to-start swipe after horizontal slop outside buttons, handles and system edges. Reveal Remove. Below half width spring back. Beyond it remove once on release. Keep current removal explicit in the menu. Undo restores that occurrence. Clear stale Undo on a newer edit.
- [ ] **Visible result** Neighbors move aside without a second button row. Reordering preserves playing identity and radio.
- [ ] **Unit** Assert non-overlapping 48 dp hit bounds. Cover variable heights, every header boundary, first and last current positions, repeated tracks, shuffle, refresh, canceled autoscroll, feedback counts, protected current and Undo. Run `./gradlew :core:playback:jvmTest`.
- [ ] **Live** On Poco shuffle a long queue with duplicates. Check initial current visibility. Drag through an edge, cancel, then drop. Swipe the second copy away and undo. Check continuous audio and Next. Repeat via TalkBack and desktop mouse and menu.
- [ ] **Perf** Probe handle drags across the viewport on both builds, allowing main's long press. Probe swipe returns on head. Fail more than one move per drop or any move on cancel.

## PR 3C · Reorder editable playlists

- [ ] **Depends on** 2B and 3B.
- [ ] **Files** `screens/collection/{CollectionScreen,CollectionPresenter}.kt`, `screens/CollectionPresenterTest.kt` and `PlaylistGesturesTest.kt`.
- [ ] **Change** Where `entryIds` exists, reuse 3B's dense row, immediate handle, autoscroll, feedback, swipe, menu and TalkBack actions. Replace both 40 dp phone edit controls with the 48 dp handle and menu. Preserve missing-file indicators. Exclude headers, shelves and paging. Resolve entry IDs again at commit. Cancel on external edits. Use the editor once and `undoRemove` for the original index. Keep other sources read-only.
- [ ] **Visible result** Order survives reopening. Removal leaves the audio file and playing queue alone.
- [ ] **Unit** Assert both hit bounds at 48 dp or larger. Cover repeated songs, stale IDs after sync, cancel, feedback counts, edge scroll, Undo and zero editor calls on read-only pages.
- [ ] **Live** On Poco move the second copy to first while a different queue plays. Swipe another, undo and reopen. Verify order, uninterrupted audio and no edit on a Spotify playlist. On desktop compare handle and menu moves.
- [ ] **Perf** Probe long-playlist drags on both builds and swipe returns on head. Fail more than one repository reorder per drop or any on cancel.

## PR 5B · Publish only the accepted variant

- [ ] **Depends on** 3C and all predecessors. Keep debug as the published default pending acceptance. This plan authorizes no release.
- [ ] **Files** `README.md`, `androidApp/README.md`, `docs/CURRENT_STATE.md`, the project `AGENTS.md` shipping preference and changed `androidApp/src/main/{baseline-prof.txt,baselineProfiles/startup-prof.txt}`.
- [ ] **Change** Switch manual release instructions to the gate's saved `androidApp-optimized.apk`. Keep debug for development. Correct the schema formula and replace the invalid full-code rollback command at `androidApp/README.md:35`. On a known-good same-schema commit use `./gradlew :androidApp:assembleOptimized -PkainosVersionCode="$n"` with the low part and checks above. Require the same signer and a higher full code.
  - Regenerate profiles per `androidMacrobenchmark/README.md` on a disposable emulator. Commit changes before freezing the revision. Run 5A on that clean revision with `--skip-profile` only after matching the regenerated files. Keep the report, APK, mapping, hash and logs together. Repeat the gate on full-history main. Any changed digest requires fresh owner acceptance.
  - Only on a shipping request copy those bytes to `release/`, recheck SHA-256 and publish an official Latest release alongside `kainos-player-linux-*.tar.gz` under the existing tag convention.
- [ ] **Visible result** The published APK matches the accepted phone build byte for byte.
- [ ] **Unit** Run `./gradlew jvmTest :core:playback:testAndroidHostTest :sync:testAndroidHostTest :core:data:verifyCommonMainKainosDatabaseMigration :desktopApp:createDistributable :androidApp:assembleDebug :androidApp:assembleOptimized :androidApp:lintDebug` and 5A's tests. Run `python3 scripts/perf/android-apk-check.py "$debug" "$saved" --build-tools "$tools"` on same-commit artifacts. Verify baseline profile, notices, package, signer, version and digest. Retrace optimized-only failures with the saved mapping. Keep instrumentation rules out of production.
- [ ] **Live** Require a complete emulator report, every printed manual check and every owner check below on the same APK hash. Record results with log times. Failed or untested items keep the switch pending.
- [ ] **Perf** Compare optimized main first and candidate on the same seeded AVD using `scripts/perf/android-runtime measure optimized none` and `scripts/perf/android-results.py <benchmark.json>`. Save each run before overwriting outputs. Fail over 10% growth in median cold initial display across 15 launches or over 5% growth in optimized APK bytes.

### Owner checklist on the Poco F7 Ultra

- [ ] Record HyperOS, Android, refresh rate, version, digest and times. Update in place. Check SAF grants, settings, hearts, playlists, history and paused restore.
- [ ] Repeat sheet, Back, Search and Queue with normal and disabled motion. Check haptics, playlist persistence, Undo, all skins, large text and bidirectional Library scrolling with short filters.
- [ ] In Settings open the CameraX viewfinder. Scan the PC pairing QR with ZXing. Verify the intended hub, explicit tap and matching codes before pairing. Check Home sync with old and new desktop versions. Keep pairing material out of logs.
- [ ] With 12 distinct tracks and shuffle off, do ten rapid Next actions each from notification and headset. Repeat locally and on Spotify. Check the expected entry, audio and artwork. Follow five changes locked. Check Bluetooth play, pause, previous, next and disconnect pause. Tap notification and island warm and cold.
- [ ] Sign into Spotify, cross a track boundary, try radio and Discover Weekly, and play locked for ten minutes. Cycle Wi-Fi and mobile data. Check resume position and the gate's background-start cases. Save and score the playback trace with `scripts/trace-score.py`. Record crashes, stuck buffering and manual rescues.
- [ ] Play two YouTube results, background one, verify Mix refill and cached playback offline. Check local gapless playback, Smart Mixes, history, sleep timer and track menus.
- [ ] Verify tag gain first, synced analysis second and unity without either. Edit per-track EQ, switch tracks, return, reset to auto and verify sync without interrupting playback.
