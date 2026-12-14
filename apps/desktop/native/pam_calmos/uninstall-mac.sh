#!/bin/sh
# Turns off sudo with phone on this Mac: takes back exactly what
# install-mac.sh changed. CalmOS runs it as root, after macOS's
# administrator prompt, from Settings.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }

pamlocal=/etc/pam.d/sudo_local
if [ -f "$pamlocal" ] && grep -q "pam_calmos.so" "$pamlocal"; then
  tmp=$(mktemp /etc/pam.d/.sudo_local.XXXXXX)
  grep -v "pam_calmos.so" "$pamlocal" > "$tmp" || true
  chown root:wheel "$tmp"
  chmod 444 "$tmp"
  mv -f "$tmp" "$pamlocal"
fi
rm -f /usr/local/lib/pam/pam_calmos.so.2
rm -f /etc/calmos/pam_calmos.conf
rmdir /etc/calmos 2>/dev/null || true
echo "sudo with phone is off"
