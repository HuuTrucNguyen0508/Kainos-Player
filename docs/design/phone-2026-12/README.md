# Kainos on the phone · December 2026

**I’d pick B, Tidelight.** The current cover changes the atmosphere across Home, Now Playing and the album page. A light control surface keeps the waveform and transport easy to find even when the picture is busy. It also puts the most frequently used buttons in the lower half of the phone. Bindery is the better choice if seeing every corner of an album cover matters most.

| Study | Five light screens | Light, one at a time | Dark |
| --- | --- | --- | --- |
| [A · Bindery](direction-a-bindery.html) | [Overview](renders/a-overview.png) | [Home](renders/a-home.png) · [Now Playing](renders/a-player.png) · [Library](renders/a-library.png) · [Queue](renders/a-queue.png) · [Album](renders/a-album.png) | [Home](renders/a-home-dark.png) · [Now Playing](renders/a-player-dark.png) |
| [B · Tidelight](direction-b-tidelight.html) | [Overview](renders/b-overview.png) | [Home](renders/b-home.png) · [Now Playing](renders/b-player.png) · [Library](renders/b-library.png) · [Queue](renders/b-queue.png) · [Album](renders/b-album.png) | [Home](renders/b-home-dark.png) · [Now Playing](renders/b-player-dark.png) |
| [C · Jukebox](direction-c-jukebox.html) | [Overview](renders/c-overview.png) | [Home](renders/c-home.png) · [Now Playing](renders/c-player.png) · [Library](renders/c-library.png) · [Queue](renders/c-queue.png) · [Album](renders/c-album.png) | [Home](renders/c-home-dark.png) · [Now Playing](renders/c-player-dark.png) |

### A · Bindery

Folio becomes a shelf of record sleeves, with a clothbound Favorites collection, stacked paper and a framed, uncropped cover. Serif titles and fine rules stay. The raised mini player and radio panel separate the controls from the paper beneath them.

Press a sleeve to flatten its shadow. On release the cover lifts into the player, following the existing sheet drag. **Lower Compose cost.** Keep Folio’s Android Noto Serif and Kainos Sans, ledger, album light and slider. Add a phone-only sleeve layout and cached fabric texture, with shadows reserved for the few raised surfaces. Leave desktop Folio’s tokens alone. The HTML uses system P052 and Lato.

### B · Tidelight

The playing song fills the top of Home, then its cover opens across the player above a curved control sheet. Strong sans titles sit on darkened artwork, with the station controls on a separate, pale surface. The cover edges can crop, especially on Home.

Drag up from the mini player to expand the picture and lift the controls. On a skip, crossfade the picture and sampled tint together. **Moderate Compose cost.** Reuse the Android player sheet, artwork bounds, cached AlbumLight sample and existing navigation progress. Add phone header layouts and a contrast-safe gradient. Limit crossfades to two screen-sized images and avoid live blur. Use bundled Kainos Sans on Android, with system Lato in this study. Keep desktop artwork and docking unchanged.

### C · Jukebox

A picture disc, chunky transport keys and color-coded shelves make the phone feel like a small record player. Rubik titles, a wide lime pause key and a line joining the queued records give each area a different job. The circular crop loses more art than B, so the album page also shows the full sleeve.

Press a key down 3 dp, then let it spring back. Slide the disc out of its sleeve once when opening an album. Keep it still during playback. **Higher Compose cost.** Use the bundled Rubik shown here, current player state and queue rows. Cache the grooves and highlight as a single drawing on Android phones. Clip row art once and keep the custom keys and record drawing out of the desktop skin.

## How to read the studies

- Open any HTML directly, offline. Each phone is 384 × 853 CSS pixels. Scroll inside the screens and tap a radio choice to see the selected state. These are visual studies. Buttons do not play music or change app data. All music is invented, with original Canvas covers. The M tile for Mile Seventeen is the no-art fallback.
- Append `?screen=player&long&large` for a long title at 1.3×, or `?screen=player&plain&missing` for the plain seek bar and missing artwork. Screen keys are `home`, `player`, `library`, `queue`, `album`, `home-dark` and `player-dark`. The galleries use the same music for comparison.
- A and C fold the active Home session into the mini player. B also shows it as the header. With no active track, retain the last-played or resume entry when available. Keep conditional shelves such as Discover Weekly, library shortcuts, pin editing and mix saving in the Home scroll. The full player and Queue cover the bottom bar. Search and Settings keep their own tabs.
- Keep the artist and album links, quality details and track menu. The filled shuffle control has a dot. The queue retains swipe removal, reorder, undo, playlist saving and both clear actions. Hearts, quick skips and completed plays steer Universal Radio. The two checked choices change familiarity and distance. Stop radio leaves the existing queue intact.
- In Compose, select the layout at the Android phone host. Keep desktop layouts, shared presenters and playback behavior intact. Use stable lazy-list keys, thumbnail-sized image requests and no per-row blur. Keep the existing back gesture, collapse behavior and motion scale. With animations disabled, change state immediately. Use at least 48 dp per target, let the tabs and filters scroll, wrap reasons, and reduce cover height before scrolling extra player details. Expose untruncated titles to accessibility services.
- Checks used offline headless Chromium with the supplied viewport. The PNGs show default type. Enlarged text and long titles were checked separately. Text contrast was sampled against rendered backgrounds with the text hidden. These checks cover the examples here. Android font metrics, touch feedback, real covers, TalkBack and performance with a large library still need device checks after implementation.
