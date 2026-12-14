#!/bin/sh
# Turns on approving with the phone on this Linux computer: sudo, and polkit
# (the "Authentication required" dialogs and pkexec). CalmOS runs it as root
# through pkexec, once the person has said yes in that prompt, from Settings.
# Nothing runs it otherwise.
#
#   install-linux.sh <path to pam_calmos.so> <phone's public key, base64 SPKI> [extra PAM service...]
#
# What it changes, and what uninstall-linux.sh takes back:
#   /usr/local/lib/security/pam_calmos.so   the module, root:root 444
#   /etc/calmos/pam_calmos.conf             the phone's key, root:root 644
#   /etc/pam.d/sudo, /etc/pam.d/polkit-1    one line each, first of their auth lines:
#       auth sufficient /usr/local/lib/security/pam_calmos.so   # calmos
# Extra services (say gdm-password, for the lock screen) get the same line
# only when named. On a lock screen the password is never typed, so a login
# keyring that opens with it (GNOME Keyring, KWallet) stays locked: they ask
# for the password on their own afterwards.
set -eu

module=${1:?module path}
key=${2:?phone key}
shift 2

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -f "$module" ] || { echo "No module at $module" >&2; exit 1; }
case "$key" in
  *[!A-Za-z0-9+/=]* | "") echo "That is not a key" >&2; exit 1 ;;
esac
for service in "$@"; do
  case "$service" in
    *[!A-Za-z0-9._-]* | "" | .*) echo "Not a PAM service: $service" >&2; exit 1 ;;
  esac
done

install -d -o root -g root -m 755 /usr/local/lib/security
install -o root -g root -m 444 "$module" /usr/local/lib/security/pam_calmos.so

install -d -o root -g root -m 755 /etc/calmos
conf=$(mktemp /etc/calmos/.pam_calmos.conf.XXXXXX)
{
  echo "# Written by CalmOS. Phones whose signature approves sudo and polkit here."
  echo "key $key"
  echo "# Seconds to wait for the phone before asking for the password."
  echo "timeout 20"
  echo "# Over SSH, sudo asks for the password as before."
  echo "remote no"
} > "$conf"
chown root:root "$conf"
chmod 644 "$conf"
mv -f "$conf" /etc/calmos/pam_calmos.conf

line="auth       sufficient   /usr/local/lib/security/pam_calmos.so   # calmos"
added=""
for service in sudo polkit-1 "$@"; do
  file=/etc/pam.d/$service
  [ -f "$file" ] || continue
  if ! grep -q "pam_calmos.so" "$file"; then
    tmp=$(mktemp "/etc/pam.d/.$service.XXXXXX")
    # Before the first auth line (or @include common-auth), so it is asked first; the rest is kept as it was.
    awk -v line="$line" '
      !done && ($1 == "auth" || $1 == "-auth" || ($1 == "@include" && $2 ~ /auth/)) { print line; done = 1 }
      { print }
      END { if (!done) print line }
    ' "$file" > "$tmp"
    chown --reference="$file" "$tmp"
    chmod --reference="$file" "$tmp"
    mv -f "$tmp" "$file"
  fi
  added="$added $service"
done
[ -n "$added" ] || { echo "Found neither /etc/pam.d/sudo nor /etc/pam.d/polkit-1" >&2; exit 1; }
echo "Approving with the phone is on for:$added"
