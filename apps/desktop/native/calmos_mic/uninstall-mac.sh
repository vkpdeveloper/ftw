#!/bin/sh
# Takes the CalmOS Phone Mic driver back out, from Settings > Phone as a mic >
# Remove, run as root after macOS's administrator prompt.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
target=/Library/Audio/Plug-Ins/HAL/CalmOSPhoneMic.driver
if [ -d "$target" ]; then
  rm -rf "$target"
  killall coreaudiod 2>/dev/null || launchctl kickstart -k system/com.apple.audio.coreaudiod 2>/dev/null || true
fi
echo "CalmOS Phone Mic is removed"
