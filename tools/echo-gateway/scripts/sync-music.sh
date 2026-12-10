#!/usr/bin/env bash
# Mirror ECHO_MUSIC_DIR (from .env) to the server's music folder.
#
#   ./scripts/sync-music.sh <ssh-host> [remote-music-dir]
#
# Removals propagate, but at most 25 per run, so an accidentally emptied or
# unmounted folder cannot wipe the server copy. mtimes are kept, so the
# server's scan.json stays valid for files that did not change.
set -euo pipefail

HOST="${1:?usage: sync-music.sh <ssh-host> [remote-music-dir]}"
REMOTE_MUSIC="${2:-Music/Playlist}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ECHO_MUSIC_DIR="$(sed -n 's/^ECHO_MUSIC_DIR=//p' "$ROOT/.env" | tail -1)"
ECHO_MUSIC_DIR="${ECHO_MUSIC_DIR%\"}"; ECHO_MUSIC_DIR="${ECHO_MUSIC_DIR#\"}"

if [[ -z "$ECHO_MUSIC_DIR" || ! -d "$ECHO_MUSIC_DIR" ]]; then
  echo "ECHO_MUSIC_DIR in $ROOT/.env is not a folder" >&2
  exit 1
fi
if [[ -z "$(find "$ECHO_MUSIC_DIR" -type f -print -quit)" ]]; then
  echo "$ECHO_MUSIC_DIR has no files; refusing to mirror an empty folder" >&2
  exit 1
fi

# The container runs as uid 10001 and reads only world-readable files.
rsync -a --chmod=Do+rx,Fo+r --delete-after --max-delete=25 \
  -e "ssh -o BatchMode=yes -o ConnectTimeout=10" \
  "$ECHO_MUSIC_DIR/" "$HOST:$REMOTE_MUSIC/"
