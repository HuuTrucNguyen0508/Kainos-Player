#!/usr/bin/env bash
# Build the pinned, patched upstream Spotify Connect receiver and the Kainos metadata helper locally.
# The helper (Discover Weekly, playlists, Search radio) is built from tools/kainos-spotify-rootlist
# every time so the installed copy cannot fall behind its source again.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUNTIME="$ROOT/tools/librespot-runtime"
if ! command -v cargo >/dev/null 2>&1; then
  echo "Install Rust/Cargo and ALSA development libraries, then run this script again." >&2
  exit 1
fi
# librespot 0.8.0 plus the patches in tools/librespot-patches (Spotify changes 0.8.0 cannot handle).
# rustls instead of native-tls: openssl-sys for 0.8.0 refuses OpenSSL 4.
LIBRESPOT_SRC="$(mktemp -d)"
trap 'rm -rf "$LIBRESPOT_SRC"' EXIT
git clone --quiet --depth 1 --branch v0.8.0 https://github.com/librespot-org/librespot.git "$LIBRESPOT_SRC"
for patch in "$ROOT"/tools/librespot-patches/*.patch; do
  git -C "$LIBRESPOT_SRC" apply "$patch"
done
cargo install --path "$LIBRESPOT_SRC" --locked --root "$RUNTIME" \
  --no-default-features --features rustls-tls-native-roots,rodio-backend,with-libmdns
"$RUNTIME/bin/librespot" --version

cargo build --release --locked --manifest-path "$ROOT/tools/kainos-spotify-rootlist/Cargo.toml"
mkdir -p "$RUNTIME/bin"
# Replace atomically: a running Kainos may start the helper at any moment.
staged_helper="$(mktemp "$RUNTIME/bin/.kainos-discover-weekly.XXXXXX")"
trap 'rm -f "$staged_helper"; rm -rf "$LIBRESPOT_SRC"' EXIT
install -m 0755 "$ROOT/tools/kainos-spotify-rootlist/target/release/kainos-spotify-rootlist" "$staged_helper"
# With no arguments the helper prints its usage, which names every mode, and exits 2.
usage="$("$staged_helper" 2>&1 || true)"
if [[ "$usage" != *"radio:"* ]]; then
  echo "The built kainos-discover-weekly has no radio mode; check tools/kainos-spotify-rootlist." >&2
  exit 1
fi
mv -f "$staged_helper" "$RUNTIME/bin/kainos-discover-weekly"
echo "Installed $RUNTIME/bin/kainos-discover-weekly (Discover Weekly, playlist and radio modes)."
