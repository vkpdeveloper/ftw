#!/bin/sh
# Installs CalmOS's audio drivers on this Mac. CalmOS runs it as root, once the
# person has said yes in macOS's administrator prompt, from Settings > Phone as
# a mic > Install (CalmOSPhoneMic.driver) or Settings > Phone as a headset >
# Install (CalmOSPhone.driver). Nothing runs it otherwise.
#
#   install-mac.sh <path to a driver> [<path to another driver>]
#
# What it changes, and what uninstall-mac.sh takes back:
#   /Library/Audio/Plug-Ins/HAL/CalmOSPhoneMic.driver   root:wheel, 755
#   /Library/Audio/Plug-Ins/HAL/CalmOSPhone.driver      root:wheel, 755
# Then it restarts coreaudiod, so apps list the new devices; sound on the Mac
# stops for a second while it does.
set -eu

[ "$#" -ge 1 ] || { echo "No driver given" >&2; exit 1; }
[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
hal=/Library/Audio/Plug-Ins/HAL

for driver in "$@"; do
  name=$(basename "$driver")
  case "$name" in
    CalmOSPhoneMic.driver | CalmOSPhone.driver) ;;
    *) echo "That is not a CalmOS audio driver: $name" >&2; exit 1 ;;
  esac
  [ -d "$driver" ] && [ -f "$driver/Contents/Info.plist" ] || { echo "No driver at $driver" >&2; exit 1; }
done

install -d -o root -g wheel -m 755 "$hal"
for driver in "$@"; do
  name=$(basename "$driver")
  tmp=$(mktemp -d "$hal/.calmos.XXXXXX")
  cp -R "$driver" "$tmp/$name"
  chown -R root:wheel "$tmp/$name"
  chmod -R u=rwX,go=rX "$tmp/$name"
  # Copied out of a downloaded app it may carry the quarantine mark, which keeps coreaudiod from loading it.
  xattr -dr com.apple.quarantine "$tmp/$name" 2>/dev/null || true
  rm -rf "${hal:?}/$name"
  mv "$tmp/$name" "$hal/$name"
  rmdir "$tmp"
  echo "Installed $name"
done

killall coreaudiod 2>/dev/null || launchctl kickstart -k system/com.apple.audio.coreaudiod 2>/dev/null || true
