#!/bin/sh
# Lets the phone answer this Mac's own administrator prompts (System Settings'
# "... is trying to modify system settings", installers asking for an admin)
# with a fingerprint. CalmOS runs it as root, once the person has said yes in
# macOS's administrator prompt, from Settings > Phone as a remote > Admin
# prompts with my phone. Nothing runs it otherwise.
#
#   install-mac-auth.sh <path to CalmOSAuth.bundle> <phone's public key, base64 SPKI> [right ...]
#
# With no rights named it wraps DEFAULT_RIGHTS below. Keychain prompts are not
# among them and cannot be: securityd asks SecurityAgent for those directly,
# outside the authorization database.
#
# What it changes, and what uninstall-mac-auth.sh takes back:
#   /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle   the plugin, root:wheel
#   /etc/calmos/auth.conf                                      the phone's key, root:wheel 644
#   /etc/calmos/auth.key                                       the plugin's own key, root only (600)
#   /etc/calmos/auth.pub                                       its public half, for the app (644)
#   /Library/Application Support/CalmOS/auth/                  backups and the uninstaller
#   the authorization database:
#     com.vkpdeveloper.calmos.selftest      a right that only proves the plugin loads
#     com.vkpdeveloper.calmos.orig.<R>      an exact copy of right R as it was
#     com.vkpdeveloper.calmos.phone.<R>     R's own user rule, answered by the phone
#     <R>                                   becomes "any one of": root (when R allowed
#                                           root), entitled (when R listed it), the
#                                           phone rule, the copy of R
#
# Why that is safe: authd tries the delegates of a k-of-n rule in order and
# moves on when one is denied. The plugin only ever denies when the phone does
# not approve, so the next delegate, the untouched copy of R, shows the normal
# password prompt. Each R keeps its own "version", so when a macOS update
# brings a newer definition of R, authd replaces the wrapper with Apple's and
# the normal prompt simply comes back.
#
# The CalmOS app seals the login password to auth.pub before it answers the
# plugin, because any process running as the user can ask the app; only the
# plugin, as root, can open it with auth.key. calmos-auth-key, next to the
# bundle, makes the pair.
#
# Before it changes any right it proves authd can load the plugin, and on any
# error it puts back every right it had already changed. A right it cannot put
# back keeps its phone rule and its copy of the original, so it still falls
# back to the password.
set -eu

DEFAULT_RIGHTS="system.preferences
system.preferences.sharing
system.preferences.network
system.preferences.security
system.preferences.datetime
system.preferences.energysaver
system.preferences.printing
system.preferences.softwareupdate
system.preferences.startupdisk
system.preferences.timemachine
system.services.systemconfiguration.network
system.privilege.admin
system.install.software"

PREFIX=com.vkpdeveloper.calmos
SELFTEST=$PREFIX.selftest
PLUGIN_DIR=/Library/Security/SecurityAgentPlugins
PLUGIN=$PLUGIN_DIR/CalmOSAuth.bundle
STATE="/Library/Application Support/CalmOS/auth"
BACKUPS="$STATE/backup"
MECHANISMS='<array><string>CalmOSAuth:approve,privileged</string><string>builtin:authenticate,privileged</string></array>'

bundle=${1:?bundle path}
key=${2:?phone key}
shift 2
rights=${*:-$DEFAULT_RIGHTS}

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -d "$bundle" ] && [ -f "$bundle/Contents/MacOS/CalmOSAuth" ] || { echo "No plugin at $bundle" >&2; exit 1; }
keygen="$(dirname "$bundle")/calmos-auth-key"
[ -f "$keygen" ] || { echo "No calmos-auth-key next to the plugin" >&2; exit 1; }
case "$key" in
  *[!A-Za-z0-9+/=]* | "") echo "That is not a key" >&2; exit 1 ;;
esac
codesign --verify "$bundle" || { echo "The plugin's signature does not check out" >&2; exit 1; }
codesign --verify "$keygen" || { echo "calmos-auth-key's signature does not check out" >&2; exit 1; }

work=$(mktemp -d /tmp/calmos-auth.XXXXXX)
changed=""

db_read() { security authorizationdb read "$1" > "$2" 2>/dev/null; }
db_write() { security authorizationdb write "$1" < "$2" > /dev/null 2>&1; }
db_remove() { security authorizationdb remove "$1" > /dev/null 2>&1 || true; }
value() { plutil -extract "$1" raw -o - "$2" 2>/dev/null || true; }
drop() {
  file=$1
  shift
  for k in "$@"; do plutil -remove "$k" "$file" > /dev/null 2>&1 || true; done
}
ours() { grep -q "$PREFIX.phone." "$1"; }

restore_changed() {
  for r in $changed; do
    if [ -f "$BACKUPS/$r.plist" ]; then
      cp "$BACKUPS/$r.plist" "$work/restore.plist"
      drop "$work/restore.plist" created modified
      if ! db_write "$r" "$work/restore.plist" || ! db_read "$r" "$work/check.plist" || ours "$work/check.plist"; then
        # Leave its phone rule and its copy of the original in place: the
        # wrapper still points at them, and the copy is its password fallback.
        echo "Could not put back $r; it still falls back to the password. Run $STATE/uninstall-mac-auth.sh" >&2
        keep_uninstaller
        continue
      fi
    fi
    db_remove "$PREFIX.phone.$r"
    db_remove "$PREFIX.orig.$r"
  done
}

keep_uninstaller() {
  cp "$(dirname "$0")/uninstall-mac-auth.sh" "$STATE/uninstall-mac-auth.sh" 2>/dev/null &&
    chown root:wheel "$STATE/uninstall-mac-auth.sh" && chmod 755 "$STATE/uninstall-mac-auth.sh" || true
}

finish() {
  status=$?
  if [ "$status" != 0 ]; then
    echo "Putting back what was changed" >&2
    restore_changed
    db_remove "$SELFTEST"
  fi
  rm -rf "$work"
  exit "$status"
}
trap finish EXIT
trap 'exit 1' INT TERM HUP

# 1. The plugin, where authd looks for it. Root-owned and writable by root
#    only, or authd refuses it (TN2228).
install -d -o root -g wheel -m 755 "$PLUGIN_DIR"
rm -rf "$PLUGIN.new"
ditto "$bundle" "$PLUGIN.new"
chown -R root:wheel "$PLUGIN.new"
chmod -R go-w "$PLUGIN.new"
rm -rf "$PLUGIN"
mv "$PLUGIN.new" "$PLUGIN"

# 2. The phone's key, read only from this root-owned file.
install -d -o root -g wheel -m 755 /etc/calmos
conf=$(mktemp /etc/calmos/.auth.conf.XXXXXX)
{
  echo "# Written by CalmOS. Phones whose signature answers this Mac's admin prompts."
  echo "key $key"
  echo "# Seconds to wait for the phone before the normal password prompt."
  echo "timeout 20"
} > "$conf"
chown root:wheel "$conf"
chmod 644 "$conf"
mv -f "$conf" /etc/calmos/auth.conf

# The plugin's own key: the app seals the password to auth.pub, only root
# reads auth.key. A new pair on every install.
rm -f /etc/calmos/.auth.key.new
pub=$("$keygen" /etc/calmos/.auth.key.new) || { echo "calmos-auth-key failed" >&2; exit 1; }
case "$pub" in
  *[!A-Za-z0-9+/=]* | "") rm -f /etc/calmos/.auth.key.new; echo "calmos-auth-key gave no key" >&2; exit 1 ;;
esac
chown root:wheel /etc/calmos/.auth.key.new
chmod 600 /etc/calmos/.auth.key.new
pubfile=$(mktemp /etc/calmos/.auth.pub.XXXXXX)
echo "$pub" > "$pubfile"
chown root:wheel "$pubfile"
chmod 644 "$pubfile"
mv -f /etc/calmos/.auth.key.new /etc/calmos/auth.key
mv -f "$pubfile" /etc/calmos/auth.pub

# 3. Prove authd loads the plugin before touching anything that matters.
cat > "$work/selftest.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>class</key>
	<string>evaluate-mechanisms</string>
	<key>comment</key>
	<string>CalmOS: proves the CalmOSAuth plugin loads. Allows nothing else.</string>
	<key>mechanisms</key>
	<array>
		<string>CalmOSAuth:selftest,privileged</string>
	</array>
	<key>tries</key>
	<integer>1</integer>
</dict>
</plist>
EOF
db_write "$SELFTEST" "$work/selftest.plist" || { echo "Could not add the self-test right" >&2; exit 1; }
if ! security authorize "$SELFTEST" > /dev/null 2>&1; then
  db_remove "$SELFTEST"
  echo "authd did not load the plugin, so no right was changed" >&2
  exit 1
fi

install -d -o root -g wheel -m 755 "$STATE" "$BACKUPS"

# The user rule the phone stands in for: R itself, or for a rule-of-rules
# (system.services.systemconfiguration.network) its last delegate that asks
# a user of some group.
user_rule() {
  r=$1
  out=$2
  db_read "$r" "$out" || return 1
  case "$(value class "$out")" in
    user)
      [ -n "$(value group "$out")" ] && [ "$(value authenticate-user "$out")" != "false" ] && return 0
      return 1 ;;
    rule)
      found=""
      i=0
      while d=$(plutil -extract "rule.$i" raw -o - "$out" 2>/dev/null); do
        if db_read "$d" "$work/delegate.plist" &&
           [ "$(value class "$work/delegate.plist")" = user ] &&
           [ -n "$(value group "$work/delegate.plist")" ] &&
           [ "$(value authenticate-user "$work/delegate.plist")" != "false" ]; then
          cp "$work/delegate.plist" "$work/found.plist"
          found=1
        fi
        i=$((i + 1))
      done
      [ -n "$found" ] || return 1
      cp "$work/found.plist" "$out"
      return 0 ;;
  esac
  return 1
}

listed() {
  # 1 when right file $1 (a rule-of-rules) names delegate $2.
  i=0
  while d=$(plutil -extract "rule.$i" raw -o - "$1" 2>/dev/null); do
    [ "$d" = "$2" ] && return 0
    i=$((i + 1))
  done
  return 1
}

wrapped=0
for r in $rights; do
  if ! db_read "$r" "$work/current.plist"; then
    echo "skip $r: not on this macOS"
    continue
  fi

  # 4. Back up R as it is now, unless it is already our wrapper (a reinstall).
  if ours "$work/current.plist"; then
    [ -f "$BACKUPS/$r.plist" ] || { echo "skip $r: wrapped but no backup" >&2; continue; }
  else
    cp "$work/current.plist" "$BACKUPS/$r.plist"
    chmod 600 "$BACKUPS/$r.plist"
  fi
  original="$BACKUPS/$r.plist"

  if ! user_rule "$r" "$work/user.plist"; then
    echo "skip $r: no admin user rule to answer"
    continue
  fi
  cp "$original" "$work/original.plist"
  class=$(value class "$work/original.plist")

  changed="$changed $r"

  # 5. The phone rule: R's own user rule (same group, timeout and sharing, so it
  #    reuses an earlier password exactly when R would), answered by the phone.
  cp "$work/user.plist" "$work/phone.plist"
  drop "$work/phone.plist" created modified version comment allow-root entitled entitled-group \
    vpn-entitled-group session-owner mechanisms rule k-of-n default-prompt default-button tries \
    authenticate-user password-only
  plutil -replace class -string user "$work/phone.plist"
  plutil -insert tries -integer 1 "$work/phone.plist"
  plutil -insert authenticate-user -bool true "$work/phone.plist"
  plutil -insert mechanisms -xml "$MECHANISMS" "$work/phone.plist"
  plutil -insert comment -string "CalmOS: $r answered with a fingerprint on the paired phone." "$work/phone.plist"
  db_write "$PREFIX.phone.$r" "$work/phone.plist" || { echo "Could not add the phone rule for $r" >&2; exit 1; }

  # 6. An exact copy of R, the password fallback.
  cp "$work/original.plist" "$work/orig.plist"
  drop "$work/orig.plist" created modified version
  db_write "$PREFIX.orig.$r" "$work/orig.plist" || { echo "Could not copy $r" >&2; exit 1; }

  # 7. R becomes "any one of" root, entitled, phone, copy of R.
  delegates=""
  if [ "$(value allow-root "$work/original.plist")" = true ] || { [ "$class" = rule ] && listed "$work/original.plist" is-root; }; then
    delegates="$delegates<string>is-root</string>"
  fi
  if [ "$class" = rule ] && listed "$work/original.plist" entitled; then
    delegates="$delegates<string>entitled</string>"
  fi
  delegates="$delegates<string>$PREFIX.phone.$r</string><string>$PREFIX.orig.$r</string>"
  cp "$work/original.plist" "$work/wrapper.plist"
  drop "$work/wrapper.plist" created modified comment allow-root authenticate-user group mechanisms \
    rule k-of-n session-owner shared timeout tries entitled entitled-group vpn-entitled-group \
    extract-password password-only require-apple-signed securetokenuser
  plutil -replace class -string rule "$work/wrapper.plist"
  plutil -insert k-of-n -integer 1 "$work/wrapper.plist"
  plutil -insert rule -xml "<array>$delegates</array>" "$work/wrapper.plist"
  plutil -insert comment -string "CalmOS: $r with the phone first, then the password as before. Undo: $STATE/uninstall-mac-auth.sh" "$work/wrapper.plist"
  db_write "$r" "$work/wrapper.plist" || { echo "Could not wrap $r" >&2; exit 1; }

  # 8. Read it back: authd must hold our wrapper now.
  db_read "$r" "$work/check.plist" && ours "$work/check.plist" || { echo "$r did not take the change" >&2; exit 1; }
  wrapped=$((wrapped + 1))
  echo "wrapped $r"
done

db_remove "$SELFTEST"
cp "$(dirname "$0")/uninstall-mac-auth.sh" "$STATE/uninstall-mac-auth.sh"
chown root:wheel "$STATE/uninstall-mac-auth.sh"
chmod 755 "$STATE/uninstall-mac-auth.sh"
changed=""
echo "admin prompts with phone are on ($wrapped rights)"
