# Make playback feel continuous on Android

Keep the cover in view as the mini player opens, a skip changes the music, or Back reveals the previous screen. Let a listener rearrange a queue or playlist without losing the row under their finger. Give each skin readable phone typography. Switch the published Android asset to the optimized APK only after the owner has tried those interactions and real playback on the Poco F7 Ultra.

PR 1 is already in flight. Its fixes are out of scope here. The proposed landing order is **1 → 2A → 2B → 2C → 3A → 3B → 3C → 4 → 5A → 5B**. The graph below controls when work can start.

## Branches and file ownership

| PR | Branch from main after | Files reserved for this work | Owner review before merge |
| --- | --- | --- | --- |
| 2A · Player sheet and Back | 1 | App, PlayerSheet, PlatformBackHandler on all targets | Required |
| 2B · Navigation motion | 2A | App, NavigationMotion, CollectionScreen, SearchScreen | Required |
| 2C · Cover changes | 1 | Components, AlbumLight, NowPlayingArtwork, NowPlayingScreen | Required |
| 3A · Touch feedback | 2A, 2C | PlayerSheet, Components, PlayerFeedback on all targets, NowPlayingTransport, NowPlayingProgress, NowPlayingEqualizer, TrackActionsMenu | Required |
| 3B · Queue gestures | 3A | EditableTrackList, QueueScreen, QueuePresenter | Required |
| 3C · Playlist gestures | 2B, 3B | CollectionScreen, CollectionPresenter | Required |
| 4 · Phone type | Trunk now | Skin, Theme, Skin.android, Android fonts and notices | Visual check |
| 5A · Candidate evidence | Trunk now | Android release gate and its Python tests | Release check |
| 5B · Publish the tested variant | 3C, 4, 5A | Release instructions, status, generated profiles | Owner device acceptance |

Use separate worktrees. Start 4 and 5A together. After 1, start 2A and 2C together. Once 2A lands, 2B can overlap 2C and the 3A → 3B chain. Wait for both branches before editing CollectionScreen again. Recheck the actual PR 1 file list before branching. If it added an overlapping file, wait for that file to land. Keep Gradle builds serial on this machine.

Paths below start in `shared/src/commonMain/kotlin/com/universalmusic/player/ui/`. **A** and **J** switch the source set to `androidMain` and `jvmMain`. **N** means `screens/nowplaying/`. Each UI PR also owns only its named tests under the corresponding `shared/src/{commonTest,jvmTest}/kotlin/com/universalmusic/player/ui/` tree. Use common tests for decisions and JVM Compose tests for input and animation clocks. New file names are proposals.

## Evidence for every PR

- For each UI PR, **read both UI skills** in order before work. Use `~/.claude/plugins/marketplaces/claude-plugins-official/plugins/frontend-design/skills/frontend-design/SKILL.md`, then `~/.claude/skills/ui-android/SKILL.md`. Extend the four Kainos skins. Keep their palettes, Album Light, seek shapes, light and dark behavior, and Nyx grid. Respect safe drawing and IME insets, 48 dp touch targets, TalkBack actions, keyboard controls, and reduced motion. Guard API 34 behavior on minSdk 26.
- Record base and head SHAs, device, build variant, skin, settings, steps, result, and local evidence path. A skipped or unavailable check stays unchecked. A profile generation step completed separately needs its own evidence. All three verification boxes must pass. For 2A through 3C, show the owner the interaction and wait for review before merging.
- Use JDK 17. Run `./gradlew :shared:jvmTest :androidApp:assembleDebug :androidApp:lintDebug` for UI changes, plus the checks below. Keep live and performance evidence separate.
- **Poco** means the owner drives Kainos on the Poco F7 Ultra with HyperOS. Agents never install without an explicit request. Name the target and ID before any authorized install. Never run data-clearing tests on the phone.
- **Desktop** means package with `./gradlew :desktopApp:createDistributable`. Use `scripts/perf/private_xvfb.py` with `~/.local/share/kainos-player/Xvfb`, an explicit private display, software Skiko, isolated `KAINOS_DATA_DIR`, `KAINOS_HUB_PORT`, and `KAINOS_INSTANCE`, and silent local fixtures. Drive the packaged JVM with XTEST there. Retain the run log and x11grab recording. Stop the private processes afterward. Never use the owner's seat, ydotool, or `-displayfd`. Judge order and end states here. Software rendering cannot establish phone latency.
- **Frame probe** means measure trunk first on the same Poco and same variant as the change. Fix refresh rate, animation scale, thermal conditions, list, and skin. Use three runs of ten repetitions per case. Reset `adb -s <serial> shell dumpsys gfxinfo com.universalmusic.player reset` before each short run and save the matching `framestats` immediately afterward. Split runs before the ring buffer wraps. Compare median run p95 frame time using valid frames' `FrameCompleted - IntendedVsync`. Use a Perfetto FrameTimeline trace if the timestamps are missing. Record the actual period T in ms, for example 8.33 at 120 Hz. Fail above trunk p95 + 0.25 T. For a new gesture also fail above 2 T during active movement. Keep tap or scroll comparisons separate from new gesture samples. These are proposed limits, with no measurements claimed yet.

## What the repository already supports

At `5a251b94`, the version catalog pins Compose Multiplatform 1.11.1, JetBrains Material 3 1.11.0-alpha07 and Coil 3.5.0. The table uses the resolved AARs from `./gradlew --offline :androidApp:dependencies --configuration optimizedRuntimeClasspath` and their public signatures from JDK 17 `javap`.

| Available symbol | Resolved Android artifact | Decision |
| --- | --- | --- |
| `AnchoredDraggableState`, `anchoredDraggable`, `LazyItemScope.animateItem` | Foundation 1.11.2 | Use two measured anchors and keyed item placement. |
| `ModalBottomSheet` | Material 3 1.5.0-alpha17 | Available with experimental opt-in. A dialog would separate the mini player and tab bar from the moving sheet. Keep them in one layout. |
| `PredictiveBackHandler` | Activity Compose 1.13.0 | Consume the progress flow in Android's existing back adapter. MainActivity already opts in. |
| `SharedTransitionLayout` | Animation 1.11.2 | Available. A single drag fraction can place the cover and chrome directly. Avoid a second transition clock. |

The symbol check establishes availability. It does not prove gesture arbitration, source compatibility of a particular overload, or device smoothness. No library upgrade is planned.

## PR 2A · Open and dismiss Now Playing by touch

- [ ] **Depends on** PR 1. Read both UI skills. Owner review required.
- [ ] **Files** `App.kt`, new `PlayerSheet.kt`, `PlatformBackHandler.kt`, A `PlatformBackHandler.android.kt`, J `PlatformBackHandler.jvm.kt`, and `PlayerSheetTest.kt`.
- [ ] **Change** Give the Android narrow layout one mini-to-full sheet. In App, `desktop` currently means width at least 840 dp. Check platform too. Route tap, play, close, notification, island, and `UiRequest.OPEN_NOW_PLAYING` through the same target. Keep programmatic opening possible with no mini player. Preserve remote mode. Never start, pause, or recreate playback as a side effect of moving the sheet.
  - Measure the mini bar and available height after insets. Keep the underlying tab at its original size. Move the cover, fade the mini controls and translate the tab bar with the same clamped fraction. Only the active layer takes focus or clicks. Dispose the full player when settled closed. Recalculate anchors after rotation and cancel obsolete settles on a newer intent.
  - Track vertical movement directly. Settle with `LocalSkinTokens.current.motion.spatial` duration and easing, clamping overshoot. With animations disabled, retain finger tracking and snap on release. At the top of the player accept only downward motion left over after child scrolling. Leave upward scroll, Library chrome, seek, EQ and volume alone.
  - Lock direction after touch slop on the mini body. A committed left swipe invokes Next once if available. Right invokes the existing Previous action once. A canceled swipe returns using `fastSpatial` and sends no command. Exclude buttons and system gesture edges. Keep tap and accessible skip actions.
  - Extend the existing back adapter with optional progress and cancel callbacks. Keep Settings scanner and dialog priority. Collect a single Android back flow for the top target. Preview collapse without popping. On cancellation restore the open position. On completion call the existing back decision exactly once. A newer notification open supersedes a stale gesture. Retain ordinary Back without progress, the JVM no-op and Escape routing.
- [ ] **Visible result** The mini cover rises with the finger. Reversing the gesture reveals the same row and scroll position. Back never skips two screens.
- [ ] **Unit** Drive both anchors, interrupted settle, diagonal slop, disabled Next, cancel versus commit, notification during drag, resize, zero duration, and child scroll at both ends. Assert command counts and unchanged playback identity.
- [ ] **Live** On Poco, play a local track halfway down Library. Dismiss, half-open, cancel, open fully, scroll details, then return to the top and drag down. Cancel and finish edge Back. Swipe both ways and open from the island. Require one action per commit, continuous sound, the original scroll, and no inset jump. On Desktop cross 840 dp both ways, press Space with a button focused and Escape with the player open. Require one toggle, unchanged dock behavior and no restart.
- [ ] **Perf** Use the frame probe on trunk mini taps and close taps first. Repeat on head and measure sustained drags separately. Apply the +0.25 T and 2 T limits.

## PR 2B · Show where navigation leads

- [ ] **Depends on** 2A. Read both UI skills. Owner review required.
- [ ] **Files** `App.kt`, new `NavigationMotion.kt`, `screens/collection/CollectionScreen.kt`, `screens/search/SearchScreen.kt`, and `NavigationMotionTest.kt`.
- [ ] **Change** Animate the active Android destination. Queue slides over its actual origin with `fastSpatial`. Tabs fade with `effects`, alongside the existing selection pill. Pages slide forward with `standard` and fade with `effects`. Reverse direction on pop and mirror for RTL. Use 2A's Back progress for Queue and page exits. Keep ordinary tab history and inner Back callbacks intact.
  - Key the outgoing content by its own tab and `CollectionPage.id`. Capture its page before `CollectionStack.back()` cancels the presenter. Keep loads and pending Play canceled on pop. Preserve `SaveableStateProvider` keys without mounting the same key twice. Handle first push and final pop in `PagesOverTab`, nested changes in `CollectionHost`, and Search's separate results-to-page branch. Keep split Search and docked Queue in place. Disable input, focus requests, and Back registration on outgoing content.
- [ ] **Visible result** Back reveals Queue's origin, then the open page, previous tab, and finally Home as applicable. A canceled preview changes no history. Reduced motion switches immediately.
- [ ] **Unit** Test double taps, tab reselection, interrupted push, same reference on different tabs, pending Play cancellation, restored scroll, zero scale and one active semantics tree.
- [ ] **Live** On Poco, open Library → artist → album → song → Queue. Cancel Back, then unwind one level at a time. Switch to Search, open a result page and return. Verify scroll and query survive, Settings inner Back works, and only root Home exits. On Desktop repeat with Escape and split Search. Verify Space still controls playback.
- [ ] **Perf** Frame probe trunk first for Queue open and close, tab changes and page pushes and pops separately. Fail any p95 increase over 0.25 T or continuous Back movement above 2 T.

## PR 2C · Keep the cover visible through a skip

- [ ] **Depends on** 1. Read both UI skills. Owner review required.
- [ ] **Files** `components/{Components,AlbumLight}.kt`, N `NowPlayingArtwork.kt`, N `NowPlayingScreen.kt`, and `PlayerArtworkTest.kt`.
- [ ] **Change** Keep the player artwork frame mounted across local track changes in the column and band. Remove only the two artwork `key(trackIdentity)` wrappers. Keep track-specific menus, scrub state and remote identity scoped. Opt the full and mini covers into a single Compose crossfade between Coil painters on successful load, using `motion.effects`. Include memory hits. Keep the previous painter during loading, use the seeded tile on first load, missing art or error, and ignore late results. Preserve `Precision.EXACT` for the large image, the shared loader and neighbor warming. Use `slowEffects` for Album Light in place of its fixed 700 ms. Leave scrolling thumbnails alone.
- [ ] **Visible result** A skip changes the cover and its glow without a blank frame, wrong final image, or moving controls. A shared album cover stays still.
- [ ] **Unit** Feed warm, delayed, failed, null and out-of-order images. Advance the clock through A → B → C. Check final pixels, label, stable bounds, and zero-scale behavior.
- [ ] **Live** On Poco skip rapidly across embedded, delayed, missing and repeated covers. Compare the settled art with the notification. On Desktop replay in side and bottom panes. Require correct final art and no empty flash.
- [ ] **Perf** Frame probe trunk first for warm skips and first loads separately. Fail either p95 increase above 0.25 T.

## PR 3A · Confirm deliberate touches

- [ ] **Depends on** 2A and 2C. Read both UI skills. Owner review required.
- [ ] **Files** New `PlayerFeedback.kt` with A and J actuals, `PlayerSheet.kt`, `components/Components.kt`, N `NowPlaying{Transport,Progress,Equalizer}.kt`, `screens/track/TrackActionsMenu.kt`, and `PlayerFeedbackTest.kt`.
- [ ] **Change** Send a short platform haptic at the enabled UI action. Use Android view feedback that honors system settings, with supported constants per API and a silent JVM implementation. Avoid a second pulse when the control already provides one. Cover play, pause, skip including swipe, repeat, shuffle, heart, and completed scrub. Tick on a change of quantized EQ value, with at most one tick per 80 ms and no catch-up burst. Provide pickup and changed-slot events for 3B and 3C. Emit none for position updates, canceled gestures, automatic skips, external controls or restored state.
- [ ] **Visible result** The user feels a single confirmation at the control. Holding a slider still is silent.
- [ ] **Unit** With a fake clock and feedback recorder, test duplicate callbacks, disabled controls, one seek commit, repeated EQ values, system-off behavior, and no desktop calls.
- [ ] **Live** On Poco toggle system touch feedback off and on. Tap play, heart a track through both entry points, scrub for five seconds and cross EQ zero slowly and quickly. Check counts by feel, then let the track advance unattended. Require silence with feedback off and on automatic advance.
- [ ] **Perf** Frame probe trunk first for scrub and EQ sweeps. Fail above +0.25 T p95 or more than one EQ tick in any 80 ms window in the event test.

## PR 3B · Move and remove Queue entries directly

- [ ] **Depends on** 3A. Read both UI skills. Owner review required.
- [ ] **Files** New `components/EditableTrackList.kt`, `screens/queue/{QueueScreen,QueuePresenter}.kt`, `screens/QueuePresenterTest.kt`, and `QueueGesturesTest.kt`.
- [ ] **Change** Lift the keyed song on handle pickup. Track the pointer offset across measured row midpoints and edge autoscroll. Preview order locally. Use `animateItem()` with `motion.fastSpatial` for neighbors and keep placement animation off the held row. Queue section labels currently share an item with the song. Exclude labels, Clear upcoming and the radio footer from the moving bounds. Stop autoscroll on cancel, disposal or drop. Pulse on pickup and changed slots only.
  - Use `QueueItem.id` and effective playback order, including shuffle. Resolve both identities again before one `QueuePresenter.move` on drop. Cancel a stale edit if the order changed underneath it. Preserve current identity and radio. Never rebuild a queue by playing it.
  - On Android lock end-to-start swipe only after horizontal slop outside handles, buttons and system edges. Reveal Remove. Below threshold reset, above threshold call the existing remove and Undo path once. Keep current-track removal on the explicit button or menu because it can change playback. Keep arrows, menus, accessibility actions and desktop drag. Prevent stale Undo text after a new edit.
- [ ] **Visible result** The song stays under the finger while its neighbors move. Cancel leaves the original order. Undo restores the selected occurrence of a repeated song.
- [ ] **Unit** Test duplicate tracks, variable heights, crossing sections, autoscroll cancellation, shuffle order, refresh during drag, current-track protection, and one remove per swipe. Run `./gradlew :core:playback:jvmTest` for queue and session behavior.
- [ ] **Live** On Poco shuffle a long queue with duplicates. Drag across the viewport edge, cancel once, drop once and swipe the second copy away. Undo immediately. Require the same playing ID, a continuous clock and correct Next. On Desktop repeat the move by mouse and menu in dense Queue.
- [ ] **Perf** Frame probe trunk handle drags first. Fail above +0.25 T p95 or 2 T during drag and autoscroll. Verify a single committed move per completed drag.

## PR 3C · Use the same gestures in Kainos playlists

- [ ] **Depends on** 2B and 3B. Read both UI skills. Owner review required.
- [ ] **Files** `screens/collection/{CollectionScreen,CollectionPresenter}.kt`, `screens/CollectionPresenterTest.kt`, and `PlaylistGesturesTest.kt`.
- [ ] **Change** Reuse 3B's handle, `animateItem()`, edge scrolling, haptics and swipe removal only when `entryIds` is present. Resolve the entry ID at drop or removal. Use the existing editor, one reorder on drop, and `undoRemove` to restore the entry and index. Invalidate the preview on external edits. Keep the header, album shelf and paging footer outside the gesture. Preserve menu and keyboard alternatives. Leave Spotify, YouTube, artist and album pages read-only.
- [ ] **Visible result** A moved entry stays in its new place after reopening. Swiping never deletes the file or changes the live queue.
- [ ] **Unit** Test two copies of a song, stale indices after sync, cancel, edge scrolling, Undo after removal and zero editor calls on read-only pages.
- [ ] **Live** On Poco open a Kainos playlist while a different queue plays. Drag the second copy to the first position, swipe another entry, undo and reopen. Check persisted order, uninterrupted playback and no remove action on a Spotify playlist. On Desktop verify handle and menu moves still agree.
- [ ] **Perf** Frame probe trunk long-playlist drags first. Fail above +0.25 T p95, above 2 T during movement, or more than one repository reorder per drop.

## PR 4 · Give the phone each skin's type

- [ ] **Depends on** trunk only. Read both UI skills.
- [ ] **Files** `theme/{Skin,Theme}.kt`, A `theme/Skin.android.kt`, `shared/src/androidMain/res/{font,raw}/` for fonts and license notices, and `PhoneTypographyTest.kt`.
- [ ] **Change** Bundle font files with verified redistribution terms, pinned source revision and notices. Only Rubik ships today. Match the families requested by `Skin.jvm.kt`. Use Noto Serif for Folio headings, Google Sans Flex for Folio body and Caelestia, and Fira Sans with a genuine ExtraLight face for Frost figures. If redistribution of the exact sans file cannot be established, use licensed Noto Sans for that role and disclose the substitution. Never copy a desktop installation by assumption.
  - Keep Folio's phone scale and Nyx's existing Rubik grid. For narrow Android Caelestia and Frost, start with Folio's 32/28/24 sp headlines, 22/18/16 sp titles, 16/14/12 sp body and 14/12/11 sp labels. Retain the skin weights and proportional leading. Select tokens by platform and width in the theme, including the width band in the remember key. Keep system font scaling, tabular clocks, JVM sizes and wider layouts.
- [ ] **Visible result** Folio has serif titles, Caelestia keeps its rounded lettering, and Frost has light display figures. At enlarged text sizes, controls remain reachable and track titles truncate before buttons do.
- [ ] **Unit** Check the token matrix across 839 and 840 dp, JVM and Android, and font scales 1.0, 1.3 and 2.0. Inspect the optimized package for each referenced face and notice. Run `./gradlew :shared:skinGallery` for desktop regression images.
- [ ] **Live** On Poco switch skins offline in Home, Library, Queue and Now Playing. Compare long accented titles, clocks, light and dark modes where supported, and enlarged text. Require distinct faces, readable labels and accessible transport. On Desktop compare the gallery against the running packaged app at narrow and wide widths.
- [ ] **Perf** Measure trunk `assembleOptimized` APK bytes first with `stat -c %s`. Fail a font-only increase above 4 MiB. Frame probe trunk Library flings first for each affected skin. Fail above +0.25 T p95.

## PR 5A · Identify the exact release candidate

- [ ] **Depends on** trunk only. This gate can be prepared while UI work proceeds. Run it again on the integrated candidate.
- [ ] **Files** `scripts/android-release-gate.py` and `scripts/tests/test_android_release_gate.py`.
- [ ] **Change** Put the saved APK filename, SHA-256, full signer digest, commit, version, byte count and individual check results beside the unchecked phone list in `logs/android-release-gate-<time>/summary.txt`. Record skipped tests explicitly. Extend `MANUAL` with the Poco checks below. Correct its outdated untagged levelling expectation. A file can exist after failed verification. Require a full emulator run and matching hash. A partial phone-path run or install-only report can say PASS today. Label those reports as partial and ineligible for release.
  - Keep the existing `optimized` variant. `release` is unminified. `optimized` enables R8 and resource shrinking with `proguard-android-optimize.txt` and `androidApp/proguard-rules.pro`. Instrumentation adds `optimized-test-rules.pro` and overwrites the output APK. The gate already saves the normal APK first. CI assembles both variants and publishes neither.
  - Check the optimized dependency graph and run `python3 scripts/perf/android-apk-check.py <same-build-debug.apk> <gate-copy.apk> --build-tools <sdk-build-tools-dir>`. The current graph resolves NewPipe v0.26.5, librespot Android sink and decoder 0.2.0 and protobuf-java 3.25.8. Keep javalite excluded and D-Bus on desktop. Retain existing rules for NewPipe, Rhino, NanoJSON, librespot, Spotify messages, protobuf reflection, `EndSafeNativeDecoder` and Room's `WorkDatabase_Impl` constructor. Removing that constructor previously crashed startup. Class presence cannot prove a live stream.
  - If optimized alone fails, retain its mapping and retrace the failure against same-commit debug. Isolate a missing class or reflective member before proposing a focused production rule and regression test in a follow-up. Never ship instrumentation keeps or silence all warnings. Earlier WebView and direct NewPipe tests do not establish account playback on this APK.
- [ ] **Visible result** The owner can match the tested APK to one report and see which checks still require hardware.
- [ ] **Unit** Run `python3 scripts/tests/test_android_release_gate.py`. Cover wrong signer, bad hash, incomplete stages, overwritten output, skipped account checks and refusal of physical devices. Verify digest equality against the saved bytes.
- [ ] **Live** Run `scripts/android-release-gate.py --serial <emulator-serial> --skip-profile` only on an authorized disposable emulator. Keep the committed profiles untouched in 5A. Verify normal-APK smoke, phone paths, instrumented classes and first run separately. On Poco the owner opens Settings → Advanced, records the installed version, then checks the report against the saved APK digest and version. Compare the installed signer with the report. Require a matching signer and a candidate version code at least as high as the installed code. Reserve the actual final update and retention checks for 5B.
- [ ] **Perf** First measure trunk optimized APK bytes and median process-cold initial display time on the same seeded AVD. Use `scripts/perf/android-runtime measure optimized none` and `scripts/perf/android-results.py <benchmark.json>` for 15 launches per build. Fail a size increase above 1% for this script-only PR or a startup regression above 10%.

## PR 5B · Make the accepted optimized APK the release asset

- [ ] **Depends on** 3C, 4 and 5A, including all transitive predecessors. Keep debug as the published default until owner acceptance. This plan authorizes no release.
- [ ] **Files** `README.md`, `androidApp/README.md`, `docs/CURRENT_STATE.md`, the repository `AGENTS.md` shipping preference, and regenerated `androidApp/src/main/{baseline-prof.txt,baselineProfiles/startup-prof.txt}` if changed.
- [ ] **Change** Update the manual release instructions to select only the gate's saved `androidApp-optimized.apk`. Document the actual schema-based version calculation and in-place recovery. Retain debug for development. Keep the existing release tag and Linux asset. No new publishing workflow.
  - Generate profiles on the integrated tree before freezing the revision. Follow `androidMacrobenchmark/README.md` on an authorized disposable emulator. Commit changed profiles. Run the gate on the clean revision with `--skip-profile` only after verifying the committed profiles are the ones just generated. Record the deliberate skip. Keep the APK, summary, mapping, trace and hash together locally. Use full-history main for shipping. Run the full gate again on the final main artifact. Repeat the phone checklist before shipping if merge or rebuild changes the digest. Acceptance never transfers to another hash.
  - Match the installed package and signing certificate. Optimized defaults to the debug certificate unless a release key is configured. Do not rotate keys in this change. Stop on mismatch. The version code is schema × 100,000 + commit count. `-PkainosVersionCode` overrides only the low part, in 1 through 99,999. For recovery use a known-good compatible schema, same signer and a higher valid code. Never uninstall, clear phone data or count on downgrade flags.
  - Only on an explicit shipping request, copy the accepted bytes to repository-root `release/`, compare SHA-256 again and publish alongside `kainos-player-linux-*.tar.gz` as an official Latest release. Reject Gradle's overwritten path, CI builds and a debug fallback.
- [ ] **Visible result** The Android asset matches the non-debuggable build the owner used. Existing settings, folder grants and listening history survive the update.
- [ ] **Unit** Run `./gradlew jvmTest :core:playback:testAndroidHostTest :sync:testAndroidHostTest :core:data:verifyCommonMainKainosDatabaseMigration :desktopApp:createDistributable :androidApp:assembleDebug :androidApp:assembleOptimized :androidApp:lintDebug`, the Python gate tests and 5A's APK inspection. Verify the baseline profile, signer, package, version and saved hash. Keep the emulator gate report.
- [ ] **Live** The owner completes every item printed by the gate and the Poco checklist below on the same hash. Record pass, fail or untested per item with local log times. Any failure or untested item keeps the optimized switch pending.
- [ ] **Perf** Measure trunk debug and optimized first with `stat -c %s` and the 5A startup probe in `none` mode for each variant. Fail if the candidate is as large as trunk debug, exceeds trunk optimized by over 5%, or regresses median initial display by over 10% against trunk optimized. Compare against freshly measured integrated trunk. Retain raw JSON. Emulator timing does not establish HyperOS performance.

### Owner checklist on the Poco F7 Ultra

- [ ] Record HyperOS and Android versions, refresh rate, installed version, candidate digest and test times. Update in place. Check SAF grants, settings, hearts, playlists, history and paused restore. Never run the emulator phone-path script on this phone.
- [ ] Repeat the sheet, predictive Back, Search and Queue paths with normal and disabled animation. Check haptics, playlist persistence, undo, all skins and large text. Confirm Library scroll works both ways with short filters.
- [ ] With at least 12 distinct tracks and shuffle off, do ten rapid Next actions separately from the notification and headset. Repeat locally and on Spotify. Check the expected entry, audio, artwork and controls. Follow five changes while locked. Check Bluetooth play, pause, previous, next and disconnect pause. Tap notification and island warm and cold.
- [ ] Sign in to Spotify, play through a natural transition, try radio and Discover Weekly, and play locked for ten minutes. Cycle Wi-Fi and mobile data. Check resume position, no crash or stuck buffering, and the gate's background-start cases. Save the playback trace and score it with `scripts/trace-score.py`. Record any manual rescue and its cause if known.
- [ ] Play two YouTube search results, background one, verify Mix refill and try cached audio offline. Check local gapless playback, Smart Mixes, history, sleep timer, track menus and old/new Home sync as listed by the gate.
- [ ] Compare tagged, analyzed untagged and unmeasured local tracks. Expect tag gain first, synced analysis second and no adjustment without either. Edit EQ, switch tracks, return, reset to auto and verify sync. Require the correct per-track curve and no audible interruption.

## Owner choices

| Question | Recommendation |
| --- | --- |
| Should narrow desktop windows get the touch sheet too? | Keep drag and predictive gestures on Android. Preserve mouse, keyboard and docking behavior at every desktop width. |
| Should Kainos have a separate haptics setting? | Follow Android's system touch feedback setting for the first release. Add no extra switch. |
| Should the four skins settle at different speeds? | Keep the existing spatial timings. Folio takes 220 ms, Frost and Nyx 260 ms, and Caelestia 500 ms with its more playful easing. Keep direct tracking identical. |
