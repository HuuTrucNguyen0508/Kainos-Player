# Tidelight on Android

The [study](direction-b-tidelight.html) sets the shape of the player. The Compose version keeps the existing navigation, presenters and sheet. It uses bundled Kainos Sans on Android. The header measures the controls before assigning space to the art. Long text, radio explanations and playback errors can shorten the picture. Short windows scroll. The system status area has a dark cap on art pages, so the icons have a stable background even after the header scrolls away.

## Screen checklist

These checks trace the controls to their composables. They are a code review of reachability. Phone acceptance is still open.

| Checked | Screen | Where to find each action or state |
| --- | --- | --- |
| ✓ | Navigation | The bottom bar holds Home, Search, Library and Settings. Reselect returns to the top. Each tab keeps its own page stack and scroll state. Back and predictive Back use the existing overlay, collection, tab and root order. The mini player sits beside the tabs in short landscape windows. |
| ✓ | Home | Tap the cover caption to open Now Playing or play the last queue. The round action opens, resumes or plays according to session state. Rewind appears when history is available. A new library gets the sunset and a Library shortcut, then the existing source setup, readiness and recovery actions. Echo and first local play keep their conditional cards. |
| ✓ | Home shelves | Favorites shows counts, play and shuffle. Continue listening plays from the selected position and offers the track menu. Pins keep play, edit, move, remove and unavailable states. Suggested pins, mixes, Discover Weekly with busy and failure states, library shortcuts and history shelves use the existing data and actions. |
| ✓ | Search | Type in the raised field to search or tap the cross to clear the query. Spotify and YouTube tracks, artist and album pages, per-source failures, loading, empty results and track menus retain the existing callbacks. The playback setting still controls radio continuation. |
| ✓ | Library | The collapsing title, rescan, search, clear, five tabs, Local files only, Favorites only and Ready offline filters remain. Song count, source counts, refresh and saved-copy messages, sort, play all or favorites and shuffle stay with the list. The filters share a line with the tabs in short landscape windows. Empty, scanning, provider error and offline rows still come from the presenter. |
| ✓ | Collections | The art header holds Back, Open on provider or Add the current queue when available, title, source, facts and an artist link when available. Play, Shuffle and Start radio sit on the curve. Albums have numbered tracks. Artist pages keep albums and songs. Folder, playlist, pin, load more, retry and unavailable cases retain their existing handlers. Editable Kainos playlists keep drag, move, swipe, remove and Undo. Provider lists stay read-only. |
| ✓ | Rewind and history | Home opens the date groups. A sitting opens its song list, Load paused, Save as playlist and Start radio. History pages keep their date and summary cards in place of fabricated cover art. |
| ✓ | Mini player | Tap or drag up, swipe previous or next, play or pause and skip. The rail shows progress or buffering. Drag uses measured artwork and button bounds. With no current track the tabs stand alone. |
| ✓ | Now Playing | Down arrow, sheet drag or Back closes. The menu sits above the image. Below it are heart, artist and album links, radio reason, waveform or plain seek, elapsed and total time, shuffle, previous, play or pause, next, repeat, volume, sleep, per-track EQ when supported and Queue. A filled button with a dot marks active shuffle or repeat. |
| ✓ | Playback details | The scrolling area keeps provider, quality, actual source, sync warning, availability, details, match correction, Spotify output, retry, fallback and diagnostics. Device selection, messages, transfer and remote controls reuse the existing device UI. |
| ✓ | Sleep and EQ | Sleep keeps duration presets, end of track, time remaining and cancel. EQ keeps its enable switch, individual band previews, save and reset to auto. The dialogs follow the skin's type, colour and shape. |
| ✓ | Queue | Close, save, clear with confirmation, shuffle order, played, current and upcoming rows, Clear upcoming, track menu, drag preview, move, swipe and Undo stay in Queue. Removing the playing entry still needs the menu. Radio shows the reason, status, Familiarity, Distance and Stop radio. The station controls scroll independently when space runs out. |
| ✓ | Track actions and feedback | More or long press opens Play next, Add to queue, heart or remove heart, existing or new playlist, album, artist chooser, radio and applicable row actions. Notices, snackbars, confirmations and input dialogs use the shared action state and theme. |
| ✓ | Settings | The scrollable sections keep Playback (quality, levelling, EQ, Search radio), Library (duplicates), Appearance (skin, mode, tint), Music sources (folders, MediaStore, refresh, pins, Spotify and YouTube setup), Devices and sync (pairing, confirmation, sync and transfers), Downloads, Backup (export, preview and restore) and Advanced (caches, logs and diagnostics). |
| ✓ | Downloads | Wi-Fi preference, storage, active and waiting items, offline status, failure reasons, retry, download, pin, remove and empty states remain in the Downloads section. |

## Colour and pictures

System, light and dark modes use the same tint choice. Folio gives teal buttons in light mode and mint on midnight in dark mode. Everforest supplies olive and sage, Catppuccin blue, Gruvbox rust and orange, Nord steel and ice blue, Rosé Pine mauve and lilac, and Tokyo Night violet. The hue colours controls, selected rows, the top wash and the fallback landscape. Text and button ink are contrast-adjusted against their surfaces. A separate pink heart stays recognisable by its filled shape.

Covers within a 0.78–1.25 aspect ratio and at least 62% of the requested width on their shorter side fill the picture. Other images fit inside the drawn horizon at up to 1.3 times their intrinsic size. Letterboxing is preserved. Missing and failed images leave the sunset visible. A measured scrim protects the white text even over white artwork. The cover and its sampled AlbumLight colour fade as one layer. During drag each page gets one frame. A fully covered page releases its header. Rows use constrained Coil requests. No scrolling blur or media URLs are added to storage.

## Checks to run

Run `./gradlew :shared:jvmTest --tests '*TidelightGalleryTest' --tests '*PlayerSheetUiTest.tidelightLandscape'` with JDK 17. The headless scenes in `shared/build/tidelight-gallery/` use 384 × 853 dp at density 2, generated covers, invented metadata and simulated system insets. The test also checks cover selection, text contrast, mini-player drag and predictive Back. The landscape test scrolls a real Library list, taps both ends and reselects its tab. Use `:shared:skinGallery` and `UniversalRadioUiTest` for desktop comparisons.

On the phone, check Kainos Sans metrics, TalkBack order and announcements, cutout and status icon changes, gesture and three-button navigation, split-screen resizing, reduced motion, predictive Back, hardware decoding, rapid skips and frame pacing with a large real library.
