#!/bin/sh
# Takes CalmOS's audio drivers back out, from Settings > Phone as a mic >
# Remove or Settings > Phone as a headset > Remove, run as root after macOS's
# administrator prompt.
#
#   uninstall-mac.sh [CalmOSPhoneMic.driver | CalmOSPhone.driver ...]
#
# With no names it takes out CalmOSPhoneMic.driver, as it always has.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ "$#" -ge 1 ] || set -- CalmOSPhoneMic.driver
hal=/Library/Audio/Plug-Ins/HAL
removed=0
for name in "$@"; do
  case "$name" in
    CalmOSPhoneMic.driver | CalmOSPhone.driver) ;;
    *) echo "That is not a CalmOS audio driver: $name" >&2; exit 1 ;;
  esac
  if [ -d "$hal/$name" ]; then
    rm -rf "${hal:?}/$name"
    removed=1
  fi
  echo "Removed $name"
done
if [ "$removed" = 1 ]; then
  killall coreaudiod 2>/dev/null || launchctl kickstart -k system/com.apple.audio.coreaudiod 2>/dev/null || true
fi
