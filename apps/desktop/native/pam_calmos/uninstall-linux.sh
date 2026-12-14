#!/bin/sh
# Turns off approving with the phone on this Linux computer: takes back
# exactly what install-linux.sh changed, in every file under /etc/pam.d.
# CalmOS runs it as root through pkexec, from Settings.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }

for file in /etc/pam.d/*; do
  [ -f "$file" ] && grep -q "pam_calmos.so" "$file" || continue
  name=$(basename "$file")
  tmp=$(mktemp "/etc/pam.d/.$name.XXXXXX")
  grep -v "pam_calmos.so" "$file" > "$tmp" || true
  chown --reference="$file" "$tmp"
  chmod --reference="$file" "$tmp"
  mv -f "$tmp" "$file"
done
rm -f /usr/local/lib/security/pam_calmos.so
rm -f /etc/calmos/pam_calmos.conf
rmdir /etc/calmos 2>/dev/null || true
echo "Approving with the phone is off"
