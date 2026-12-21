# Server hub plan

Owner decision, 2026-12-21: the always-on Debian laptop `trucserver` becomes the Home sync hub, so the
phone gets the PC's new songs and hearts while the PC is off and while the phone is away on 5G. The
PC becomes a client of that hub, like the phone. The owner accepted that phone↔PC remote control and
listening handoff stop working once the PC is no longer the hub.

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
  six-digit code, never a secret) and accepts a confirmation from the same machine:
  `kainos-player --pair-confirm <code>` / `--pair-reject`, which writes a request into the data dir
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
- Loudness and per-track EQ: the PC measured them as hub. Whether a `--hub-only` server runs the
  measuring pass, and whether a desktop client sends its measurements to a hub, is not checked yet.
  The server has no host `ffmpeg`.
