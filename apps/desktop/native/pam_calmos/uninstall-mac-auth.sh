#!/bin/sh
# Turns off admin prompts with phone: takes back exactly what
# install-mac-auth.sh changed. CalmOS runs it as root from Settings, after
# macOS's administrator prompt. A copy lives in
# /Library/Application Support/CalmOS/auth, so it also works with CalmOS gone:
#
#   sudo "/Library/Application Support/CalmOS/auth/uninstall-mac-auth.sh"
#
# sudo asks for the password as it always did (or the phone, if sudo with
# phone is on); it does not go through any right this changed.
#
# Each wrapped right goes back to its backup, byte for byte as authd gave it
# out, except for its created/modified dates. A right that is no longer our
# wrapper (a macOS update replaced it) is left as macOS has it now. When a
# right cannot be read or put back, the phone rule and copy of the original
# it points at (its password fallback) and its backup all stay, and so does
# the plugin.
# Rights first, plugin last: a wrapped right without its plugin would fail.
set -eu

PREFIX=com.vkpdeveloper.calmos
PLUGIN=/Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle
STATE="/Library/Application Support/CalmOS/auth"
BACKUPS="$STATE/backup"

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }

work=$(mktemp -d /tmp/calmos-auth.XXXXXX)
trap 'rm -rf "$work"' EXIT

# authd now and then refuses a write when many come close together: try a few times.
db_write() {
  n=0
  until security authorizationdb write "$1" < "$2" > /dev/null 2>&1; do
    n=$((n + 1))
    [ $n -lt 4 ] || return 1
    sleep $n
  done
}

failed=0
if [ -d "$BACKUPS" ]; then
  for backup in "$BACKUPS"/*.plist; do
    [ -f "$backup" ] || continue
    r=$(basename "$backup" .plist)
    if ! security authorizationdb read "$r" > "$work/current.plist" 2>/dev/null; then
      echo "Could not read $r; it keeps its password fallback and its backup stays in $BACKUPS" >&2
      failed=1
      continue
    fi
    if grep -q "$PREFIX.phone." "$work/current.plist"; then
      cp "$backup" "$work/restore.plist"
      for k in created modified; do plutil -remove "$k" "$work/restore.plist" > /dev/null 2>&1 || true; done
      if db_write "$r" "$work/restore.plist" &&
         security authorizationdb read "$r" > "$work/check.plist" 2>/dev/null && ! grep -q "$PREFIX.phone." "$work/check.plist"; then
        echo "restored $r"
      else
        echo "Could not restore $r; it keeps its password fallback and its backup stays in $BACKUPS" >&2
        failed=1
        continue
      fi
    else
      echo "left $r as macOS has it"
    fi
    rm -f "$backup"
  done
fi
security authorizationdb remove "$PREFIX.selftest" > /dev/null 2>&1 || true
# The phone rules and copies no right points at any more (a right not put
# back still points at its own, so they stay), listed from authd's own table.
sqlite3 -readonly /var/db/auth.db "select name from rules where name like '$PREFIX.%' and id not in (select d_id from delegates_map)" 2>/dev/null |
  while read -r n; do security authorizationdb remove "$n" > /dev/null 2>&1 || true; done

if [ "$failed" != 0 ]; then
  # Keep the plugin: a right still wrapped needs it to fall back to the password.
  echo "Some rights were not restored; the plugin stays until they are" >&2
  exit 1
fi

rm -rf "$PLUGIN"
rm -f /etc/calmos/auth.conf /etc/calmos/auth.key /etc/calmos/auth.pub
rmdir /etc/calmos 2>/dev/null || true
rm -rf "$STATE"
rmdir "/Library/Application Support/CalmOS" 2>/dev/null || true
echo "admin prompts with phone are off"
