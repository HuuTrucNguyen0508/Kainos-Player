# Server hub plan

Owner decision, 2026-12-21: the always-on Debian laptop `trucserver` becomes the Home sync hub, so the
phone gets the PC's new songs and hearts while the PC is off and while the phone is away on 5G. The
PC becomes a client of that hub, like the phone. The owner accepted that phone↔PC remote control and
listening handoff stop working once the PC is no longer the hub.

**Status, 2026-12-21: rolled out.** The server hub runs, and the phone and the PC are paired with it as
clients. See [Deployed](#deployed-2026-12-21) at the end.

## Why it was the PC

Home sync was built around "the PC is the hub": the hub is the desktop app (`kainos-player`, or
`--hub-only`) and owns the library the phone syncs against. Only the Echo gateway moved to
`trucserver` on 2026-12-10 (`docs/plans/echo-gateway.md`). On 2026-12-21 a song downloaded and hearted
on the PC (`Sān-Z - The Heartbeat.flac`, on the PC since 2026-12-20 01:39) never reached the phone:
the phone's last good sync was 2026-12-20 15:51, then the PC went off and the phone was on 5G, where
the stored hub address `192.168.1.128:43822` is unreachable. The song was copied to the phone by hand
over Tailscale adb from the Echo mirror.

## What blocks a headless, always-on hub today

1. **Pairing needs a button on the hub.** `PairingHost` finishes only when both `confirmFromPhone` and
   `confirmFromPc` arrive; `confirmFromPc` is called only by the Settings → Devices Confirm button.
   A `--hub-only` process has no window.
2. **The phone refuses a Tailscale hub address.** `parseHubPairingLink` accepts only RFC 1918 IPv4
   hosts, and the hub's pairing link carries the LAN address it advertises over mDNS. Away from home the
   phone can reach `trucserver` only at its Tailscale address `100.100.80.93` (CGNAT range
   `100.64.0.0/10`).
3. **The PC cannot be a client from the UI.** `HomeLanSyncRole` (AUTO/HUB/CLIENT) exists in settings
   and `HomeLanSyncService` honours it, but Settings → Devices has no role choice, and the pairing UI
   (scan a QR code) is phone-only. The desktop has no camera; it needs to paste a `kainos-pair:` link.
4. **Spotify hearts and Spotify-via-YouTube cached audio cross only between documents with the same
   `spotifyAccountId`.** A hub with no Spotify login drops them. The server hub needs the owner's
   Spotify login (copy the desktop's Spotify token file once, when the PC is on) or they stop crossing.
5. **The phone build is signed with the PC's debug key** (SHA-256 `780b3387…1895`). `trucserver`'s
   debug keystore differs, so a phone build made here cannot `install -r` over the installed app without
   wiping its data. Phone builds wait for the PC (or for that keystore to be copied to the server).

## Design

- **Server process.** `kainos-player --hub-only` built from this repo on `trucserver`
  (`:desktopApp:createDistributable`, Temurin 17 at `~/.jdks/temurin-17`), run by a systemd user unit
  `kainos-hub.service` (linger is already on). Data dir `~/.universal-music-player/` on the server, role
  `HUB`, home sync enabled, binds `0.0.0.0:43822` (LAN and Tailscale; never Funnel, never Serve).
- **Server library.** Local folders: `~/Music/Playlist` (the Echo mirror the PC pushes hourly, read-only
  for the hub) and `~/Music/Kainos-Vault` (vault folder, where the hub writes files it receives). The
  vault folder must not be `~/Music/Playlist`: `sync-music.sh` runs `rsync --delete-after`, which would
  delete anything the hub wrote there within the hour.
- **Headless approval.** In `--hub-only` mode the hub logs each pairing attempt (device name and the
  attempt ID and six-digit code) and accepts a confirmation from the same machine:
  `kainos-player --pair-confirm <attempt-id> <code>` / `--pair-reject <attempt-id>`, which writes a request into the data dir
  (mode 0600, owner-only directory) that the running hub reads, matches against the active attempt's
  code and attempt id, and answers with `confirmFromPc` / `rejectFromPc`. Nothing new listens on the
  network. The code compare stays: the owner reads the phone's code and the agent or owner runs the
  command with that code.
- **Pairing link with a Tailscale host.** The hub can advertise an explicit host
  (`KAINOS_HUB_ADVERTISE_HOST=100.100.80.93`). `--hub-only --pair-link` (or the hub log at start)
  prints the `kainos-pair:` link. `parseHubPairingLink` also accepts `100.64.0.0/10`. The phone stores
  that address, so sync works at home and on 5G through Tailscale.
- **PC as client.** Settings → Devices on desktop gets "This PC is the hub / Sync through another hub".
  Choosing the latter sets `homeLanSyncRole = CLIENT`, stops the local hub and shows the client pairing
  flow with a paste field for a `kainos-pair:` link (the phone flow, without the camera). Foreground
  auto-sync applies to the desktop client the same way as on the phone (window focus as foreground).
- **Unchanged.** Wire protocol, routes, the TLS pin, the vault and cached-audio Transfer/Skip
  confirmations, and heart/pin/playlist/loudness/EQ merge rules.

## Rollout

1. Code (this branch): headless approval, advertise host + `100.64.0.0/10`, desktop client mode. Tests in
   `sync` and `shared` jvmTest.
2. Deploy the hub to `trucserver` and leave it unpaired. Nothing changes for the phone or PC yet.
3. When the PC is on: copy the PC's debug keystore (or build there), install the new phone build on the
   POCO F7 Ultra (`100.115.143.49:5555`), update the PC, copy the Spotify login to the server hub, then
   re-pair the phone and the PC with the server hub in one sitting, so neither is left without a hub.
4. Record the result in `docs/CURRENT_STATE.md` and `AGENTS.md`.

## Known costs

- Phone↔PC remote control and listening handoff stop (a `--hub-only` process never exposes a player).
- Loudness and per-track EQ (checked in code, 2026-12-21). A `--hub-only` process does run the
  measuring pass: `AppContainer` scans the local library at start whatever the mode, and
  `refreshLocalLibraryAndAwait` → `startAnalysisPasses` runs `LocalLoudnessPass` and `LocalEqPass`
  with no hub-only gate. Both analysers exist only when `ffmpeg` is on `PATH`
  (`createLocalLoudnessAnalyzer` / `createLocalEqAnalyzer` return null otherwise), and the server has no
  host `ffmpeg`, so at first the server hub measured nothing (`ffmpeg` was installed on 2026-12-21, see
Deployed). A desktop client does send its own
  measurements: Sync now posts `port.export(deviceId)` on `/v3/loudness` and `/v3/eq` and imports the
  reply, and the hub imports the PC's rows for files it has. But nothing relays: `exportLoudness` sends
  only rows the sender measured itself (`LoudnessOrigin.MEASURED`), and `exportEq` sends only the
  sender's own auto curves (edits do travel and relay, newest edit wins). So the phone gets levelling and
  auto EQ through the server hub only for files the server measured itself. Fix by installing `ffmpeg` on
  the server (it then measures `~/Music/Playlist` and the vault at nice 19 / idle I/O), or by letting the
  hub re-export synced rows; the first needs no code.
- Relay through the hub. Hearts, Kainos playlists and Home pins merge into the hub's own database and the
  hub answers with the merged document, so they pass from one client to another through the hub
  (transitive). Exceptions: Spotify-scoped app hearts and Spotify playlist pins cross only between
  documents with the same `spotifyAccountId` (`mergeHeartOps` drops them when the hub has no Spotify
  login, see blocker 4); device `local:` hearts stay on the device and travel as portable
  `localfile:<basename>` ops, which the hub keeps until a file matches. Files do not relay on their own:
  a vault file or cached audio the PC has reaches the phone only after the PC's Sync now offers it to the
  hub (Transfer ↑) and then the phone's offers it from the hub (Transfer ↓); each is a confirmation on that
  device. Portable local hearts count as hearted for the hub's "hearted only" vault filter.

## What step 1 added (branch `feat/server-hub-code`)

- `kainos-player --hub-only` logs the escaped peer name, attempt ID and six-digit code for each
  pairing attempt. At startup it prints its pairing link (`Kainos pairing link: kainos-pair:3?…`).
- `kainos-player --pair-confirm <attempt-id> <code>`, `--pair-reject <attempt-id>` and `--pair-link`
  publish independent requests in `<data dir>/home-lan/pairing-requests/` (mode 0700, files 0600).
  The hub checks for requests every second and answers each in its own result file. The command
  prints the answer on the terminal and exits non-zero on failure.
  The Linux hub checks the owner and permissions on the open request and rejects requests over 4 KiB
  or older than 15 seconds. The data directory and its Home sync directory must belong to the hub
  user and grant write access only to that user. The request directory must be private to the hub user.
  A stale attempt ID leaves the current pairing alone. A wrong code for the active attempt ends it,
  so the other device starts again. A GUI hub uses its own Confirm button.
- `KAINOS_HUB_ADVERTISE_HOST` sets the pairing link's host (an RFC 1918 or `100.64.0.0/10` IPv4
  literal; anything else is ignored with a warning). The stored hub address is probed first and mDNS is
  the fallback, as before; nothing else filters a `100.x` address.
- A `--hub-only` process whose role is CLIENT exits 0 with a message, so an enabled unit does not loop.
- Settings → Devices and sync on desktop: "This PC is the hub" / "Sync through another hub". The latter
  stops the hub, disables its start at login (the GUI no longer re-enables it at startup while the role is
  CLIENT, and a client refuses to turn it on), and pairs by pasting the hub's link. A GUI blocked by
  another process holding the hub lock asks the owner to stop it before switching roles. A running
  hub-only process exits if it reads CLIENT from persisted settings. A desktop client
  syncs on window focus with the same 10-minute throttle as a phone resume. Remote control on a desktop
  client points at the server hub, which has no player ("running Home sync without the player").

## Deployed (2026-12-21)

- **Hub.** systemd user unit `kainos-server-hub.service` on `trucserver` (enabled, linger on) runs
  `~/kainos-hub/run-hub.sh --hub-only`: Temurin 17, `-Xmx512m`, headless, on the jars of a
  `createDistributable` build copied to `~/kainos-hub/app`. `Environment=KAINOS_HUB_ADVERTISE_HOST=100.100.80.93`,
  `Restart=on-failure`, StartLimit 5 per 600 s. About 160 MB resident. Logs: `journalctl --user -u
  kainos-server-hub`. jlink on the server needs `objcopy`; a user-extracted binutils sits in
  `~/.local/opt/binutils` (build with `PATH=$HOME/.local/opt/binutils/bin:$PATH`). Stop the unit before
  replacing jars under `~/kainos-hub/app`: a running JVM that loses a jar fails its shutdown with
  `NoClassDefFoundError`.
- **Library.** Unlike the design above, the hub has one folder, `~/Music/Kainos-Vault`, which is both
  its library and its vault. It was seeded with hard links from the Echo mirror `~/Music/Playlist` (525
  files), so the mirror's `rsync --delete-after` never touches what the hub writes.
- **Spotify.** The hub's `kainos.db` carries the owner's Spotify account id in `library_meta`, so Spotify
  hearts and pins cross. No Spotify tokens were copied: the hub never calls Spotify, and a shared refresh
  token could sign the PC out.
- **Pairing.** Phone (POCO F7 Ultra, versionCode 1100882 built on the PC with
  `-PkainosVersionCode=882`, since this branch's own commit count would be a downgrade) paired over
  Tailscale at 10:56; the PC (`TheAdenKingof`, Settings → Sync through another hub) at 12:50. Its
  hearts reached the hub at once. An attempt lives 2 minutes, so relay the code first and confirm
  immediately with `~/kainos-hub/run-hub.sh --pair-confirm <attempt-id> <code>`.
- **Tailscale on the phone.** Kainos had been split-tunnelled out of Tailscale (owner decision of
  2026-11-28). With the app excluded it cannot reach `100.100.80.93`, so the owner put it back in the
  tunnel. Watch for the playback issue that exclusion was for.
- **Remote-control polling.** A hub with no player used to hand every poll a direct-intent lease, which
  made each visible client refresh its poll every 2 s with a new TLS handshake. Since 6b57d87d only a hub
  with a GUI player issues the lease, so a client of the server hub keeps one 20-second held poll.
- **Loudness and EQ.** `ffmpeg` installed on the server from Debian; the hub measures the vault in its
  background pass and sends the results to clients over `/v3/loudness` and `/v3/eq`.
- **Song analysis (2026-12-26).** The hub runs the schema 12 build with the song analysis. The first pass
  over 525 files took about 30 minutes at nice 19, and the phone drew its first waveforms after the next
  sync. The previous package and data directory are in `~/kainos-hub/backup-2026-12-26`; roll back both
  together, because an older build cannot open a schema 12 database.
