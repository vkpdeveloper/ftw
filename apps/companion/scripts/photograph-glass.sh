#!/usr/bin/env bash
# Opens the app's real windows with sample data on a Mac, one after the other, and photographs the screen.
# Usage: scripts/photograph-glass.sh <out dir>
set -euo pipefail
cd "$(dirname "$0")/.."
out=$1
mkdir -p "$out"
cargo build -q -p calm-app --locked

# One of the system's own pictures as the desktop, so there is something for the glass to bend.
picture=$(find "/System/Library/Desktop Pictures" -maxdepth 1 -name '*.heic' | sort | head -n 1)
[ -z "$picture" ] || osascript -e "tell application \"System Events\" to set picture of every desktop to \"$picture\"" || true

photograph() {
  target/debug/calmos --live "$@" &
  local app=$!
  sleep 5
  screencapture -x "$out/$(echo "$*" | tr ' ' '-').png" || true
  kill "$app" 2>/dev/null || true
  wait "$app" 2>/dev/null || true
}

sw_vers
for what in home photos settings bar call banner mirror; do
  photograph "$what"
  photograph "$what" light
done
