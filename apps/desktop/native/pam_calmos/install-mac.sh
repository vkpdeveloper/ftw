#!/bin/sh
# Turns on sudo with phone on this Mac. CalmOS runs it as root, once the
# person has said yes in macOS's administrator prompt, from Settings > Phone
# as a remote > Approve sudo on my phone. Nothing runs it otherwise.
#
#   install-mac.sh <path to pam_calmos.so.2> <phone's public key, base64 SPKI>
#
# What it changes, and what uninstall-mac.sh takes back:
#   /usr/local/lib/pam/pam_calmos.so.2   the module, root:wheel 444
#   /etc/calmos/pam_calmos.conf          the phone's key, root:wheel 644
#   /etc/pam.d/sudo_local                one line, "auth sufficient pam_calmos.so"
# sudo_local is the file macOS keeps across updates for local sudo rules
# (macOS 14 and later); /etc/pam.d/sudo itself is never touched.
set -eu

module=${1:?module path}
key=${2:?phone key}

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -f "$module" ] || { echo "No module at $module" >&2; exit 1; }
case "$key" in
  *[!A-Za-z0-9+/=]* | "") echo "That is not a key" >&2; exit 1 ;;
esac
[ -f /etc/pam.d/sudo ] && grep -q "sudo_local" /etc/pam.d/sudo || { echo "This macOS has no sudo_local (macOS 14 or later)" >&2; exit 1; }

install -d -o root -g wheel -m 755 /usr/local/lib/pam
install -o root -g wheel -m 444 "$module" /usr/local/lib/pam/pam_calmos.so.2

install -d -o root -g wheel -m 755 /etc/calmos
conf=$(mktemp /etc/calmos/.pam_calmos.conf.XXXXXX)
{
  echo "# Written by CalmOS. Phones whose signature approves sudo here."
  echo "key $key"
  echo "# Seconds to wait for the phone before asking for the password."
  echo "timeout 20"
  echo "# Over SSH, sudo asks for the password as before."
  echo "remote no"
} > "$conf"
chown root:wheel "$conf"
chmod 644 "$conf"
mv -f "$conf" /etc/calmos/pam_calmos.conf

pamlocal=/etc/pam.d/sudo_local
line="auth       sufficient     pam_calmos.so"
if [ ! -f "$pamlocal" ]; then
  if [ -f /etc/pam.d/sudo_local.template ]; then
    # The template's lines are all commented out, so copying it changes nothing else.
    cp /etc/pam.d/sudo_local.template "$pamlocal"
  else
    echo "# sudo_local: local config file which survives system update and is included for sudo" > "$pamlocal"
  fi
  chown root:wheel "$pamlocal"
  chmod 444 "$pamlocal"
fi
if ! grep -q "pam_calmos.so" "$pamlocal"; then
  chmod u+w "$pamlocal"
  echo "$line" >> "$pamlocal"
  chmod 444 "$pamlocal"
fi
echo "sudo with phone is on"
