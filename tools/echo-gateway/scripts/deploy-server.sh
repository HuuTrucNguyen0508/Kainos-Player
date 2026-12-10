#!/usr/bin/env bash
# Copy the gateway to an always-on server and (re)start it there with the
# Funnel container from compose.funnel.yaml.
#
#   ./scripts/deploy-server.sh <ssh-host> [remote-dir]
#
# The server keeps its own .env (never copied): same token and skill id as
# here, but its own PUBLIC_BASE_URL, ECHO_MUSIC_DIR and ECHO_STATE_DIR.
set -euo pipefail

HOST="${1:?usage: deploy-server.sh <ssh-host> [remote-dir]}"
REMOTE_DIR="${2:-kainos-echo-gateway}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SSH=(ssh -o BatchMode=yes -o ConnectTimeout=10)

rsync -a --delete -e "${SSH[*]}" \
  --exclude .env --exclude 'state/' --exclude 'tailscale-state/' \
  --exclude .venv --exclude .pytest_cache --exclude __pycache__ \
  --exclude 'alexa-skill/node_modules/' --exclude fixtures/long.flac --exclude '*.aac' \
  "$ROOT/" "$HOST:$REMOTE_DIR/"

# shellcheck disable=SC2029  # REMOTE_DIR is meant to expand here
"${SSH[@]}" "$HOST" "cd '$REMOTE_DIR' && test -f .env || { echo 'Missing $REMOTE_DIR/.env on $HOST' >&2; exit 1; }
  docker compose -f compose.yaml -f compose.funnel.yaml up -d --build --remove-orphans &&
  docker compose -f compose.yaml -f compose.funnel.yaml ps"
