#!/bin/sh
# Installs the CalmOS Phone Mic driver on this Mac. CalmOS runs it as root,
# once the person has said yes in macOS's administrator prompt, from Settings
# > Phone as a mic > Install. Nothing runs it otherwise.
#
#   install-mac.sh <path to CalmOSPhoneMic.driver>
#
# What it changes, and what uninstall-mac.sh takes back:
#   /Library/Audio/Plug-Ins/HAL/CalmOSPhoneMic.driver   root:wheel, 755
# Then it restarts coreaudiod, so apps list "CalmOS Phone Mic"; sound on the
# Mac stops for a second while it does.
set -eu

driver=${1:?driver path}
hal=/Library/Audio/Plug-Ins/HAL
name=CalmOSPhoneMic.driver

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -d "$driver" ] && [ -f "$driver/Contents/Info.plist" ] || { echo "No driver at $driver" >&2; exit 1; }
[ "$(basename "$driver")" = "$name" ] || { echo "That is not the CalmOS Phone Mic driver" >&2; exit 1; }

install -d -o root -g wheel -m 755 "$hal"
tmp=$(mktemp -d "$hal/.calmos.XXXXXX")
cp -R "$driver" "$tmp/$name"
chown -R root:wheel "$tmp/$name"
chmod -R u=rwX,go=rX "$tmp/$name"
# Copied out of a downloaded app it may carry the quarantine mark, which keeps coreaudiod from loading it.
xattr -dr com.apple.quarantine "$tmp/$name" 2>/dev/null || true
rm -rf "${hal:?}/$name"
mv "$tmp/$name" "$hal/$name"
rmdir "$tmp"

killall coreaudiod 2>/dev/null || launchctl kickstart -k system/com.apple.audio.coreaudiod 2>/dev/null || true
echo "CalmOS Phone Mic is installed"
