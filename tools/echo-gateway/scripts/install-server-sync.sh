#!/usr/bin/env bash
# On the desktop: keep the server's music copy current, and (with --tunnel)
# bring the server's now-playing API to 127.0.0.1:8788 here over ssh, so the
# Kainos "On Echo" card keeps working. Port 8788 has no token, so it is never
# published on the network; ssh carries it.
#
#   ./scripts/install-server-sync.sh <ssh-host> [--tunnel]
#
# Use --tunnel only after the local gateway container is stopped: both want
# 127.0.0.1:8788.
set -euo pipefail

HOST="${1:?usage: install-server-sync.sh <ssh-host> [--tunnel]}"
TUNNEL="${2:-}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
UNIT_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"

# Unit files take these verbatim; keep them to characters systemd will not reinterpret.
for value in "$ROOT" "$HOST"; do
  if [[ ! "$value" =~ ^[A-Za-z0-9._/@-]+$ ]]; then
    echo "Unsupported characters in '$value'" >&2
    exit 1
  fi
done

mkdir -p "$UNIT_DIR"
cat > "$UNIT_DIR/kainos-echo-music-sync.service" <<UNIT
[Unit]
Description=Mirror the Echo playlist to $HOST
After=network-online.target

[Service]
Type=oneshot
Nice=10
IOSchedulingClass=idle
ExecStart=$ROOT/scripts/sync-music.sh $HOST
UNIT

cat > "$UNIT_DIR/kainos-echo-music-sync.timer" <<UNIT
[Unit]
Description=Mirror the Echo playlist to $HOST hourly

[Timer]
OnStartupSec=5min
OnUnitActiveSec=1h
Persistent=true

[Install]
WantedBy=timers.target
UNIT

cat > "$UNIT_DIR/kainos-echo-now-playing-tunnel.service" <<UNIT
[Unit]
Description=Echo now-playing API from $HOST on 127.0.0.1:8788
After=network-online.target
StartLimitIntervalSec=0

[Service]
ExecStart=/usr/bin/ssh -N -o BatchMode=yes -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=3 -L 127.0.0.1:8788:127.0.0.1:8788 $HOST
Restart=always
RestartSec=30

[Install]
WantedBy=default.target
UNIT

systemctl --user daemon-reload
systemctl --user enable --now kainos-echo-music-sync.timer
if [[ "$TUNNEL" == "--tunnel" ]]; then
  systemctl --user enable --now kainos-echo-now-playing-tunnel.service
fi
systemctl --user list-timers kainos-echo-music-sync.timer --no-pager
