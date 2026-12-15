#!/bin/sh
# Lets the phone answer this Mac's own administrator prompts (System Settings'
# "... is trying to modify system settings", installers asking for an admin)
# with a fingerprint. CalmOS runs it as root, once the person has said yes in
# macOS's administrator prompt, from Settings > Phone as a remote > Admin
# prompts with my phone. Nothing runs it otherwise.
#
#   install-mac-auth.sh <path to CalmOSAuth.bundle> <phone's public key, base64 SPKI> [right ...]
#
# With no rights named it looks at every right in the authorization database
# and wraps each one that ends in an administrator's password prompt (about
# sixty on macOS 15 and 26: System Settings, Finder's "wants to make
# changes", Users & Groups, installers, background items, system extensions,
# the System keychain, ...). When it cannot list the database it falls back
# to FALLBACK_RIGHTS below. It only wraps a right when the phone is no easier
# than the password: see wrappable() below.
#
# The shared rules those rights point at (authenticate-admin-nonshared and
# the like) cannot be wrapped: authd refuses to rewrite a rule, even for root
# (checked on macOS 26), which is why each right is wrapped on its own.
#
# Keychain prompts ("... wants to use your confidential information stored
# in ... in your keychain") are not rights at all: securityd asks
# SecurityAgent for them directly, outside the authorization database, so no
# plugin is asked. Changes to the System keychain and to certificate trust
# are rights (system.keychain.modify, com.apple.trust-settings.admin) and are
# wrapped.
#
# What it changes, and what uninstall-mac-auth.sh takes back:
#   /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle   the plugin, root:wheel
#   /etc/calmos/auth.conf                                      the phone's key, root:wheel 644
#   /etc/calmos/auth.key                                       the plugin's own key, root only (600)
#   /etc/calmos/auth.pub                                       its public half, for the app (644)
#   /Library/Application Support/CalmOS/auth/                  backups and the uninstaller
#   the authorization database:
#     com.vkpdeveloper.calmos.selftest      a right that only proves the plugin loads
#     com.vkpdeveloper.calmos.orig.<id>     an exact copy of right R as it was
#     com.vkpdeveloper.calmos.phone.<id>    R's own user rule, answered by the phone
#                                           (<id> is a hash of the rule, so rights
#                                           that are alike share one: authd takes
#                                           only about a hundred new rules)
#     <R>                                   becomes "any one of": the ways into R
#                                           that never ask anyone (root, an
#                                           entitlement, being an admin already),
#                                           the phone rule, the copy of R
#   /Library/Application Support/CalmOS/auth/version, rights   what the app reads to
#                                           show whether it is installed and current
#   /Library/Application Support/CalmOS/auth/recorded   the rights whose phone
#                                           rule now ends in CalmOSAuth:done, so
#                                           their record says when the Mac turned
#                                           the saved password down
#   /Library/Application Support/CalmOS/auth/stopped   only when macOS stopped
#                                           taking new rules before every right
#                                           was wrapped: the right it stopped at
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

# The state files and what the app checks (AUTH_INSTALL_VERSION in unlock.ts).
# 2 wraps every admin right macOS lets a plugin answer (1, #259, only 13);
# 3 adds CalmOSAuth:done, so the record of the last prompt says when the
# phone approved but the Mac turned the saved password down.
VERSION=3

# Only when the database cannot be listed: the rights macOS 15 and 26 have
# that end in an administrator's password.
FALLBACK_RIGHTS="system.preferences
system.preferences.accessibility
system.preferences.accounts
system.preferences.datetime
system.preferences.energysaver
system.preferences.network
system.preferences.parental-controls
system.preferences.printing
system.preferences.security
system.preferences.sharing
system.preferences.softwareupdate
system.preferences.startupdisk
system.preferences.timemachine
system.preferences.version-cue
system.privilege.admin
system.admin
system.install.software
system.install.apple-software
system.keychain.modify
system.services.systemconfiguration.network
system.services.directory.configure
system.services.networkextension.filtering
system.services.networkextension.vpn
system.printingmanager
com.apple.desktopservices
com.apple.desktopservices.scripted
com.apple.ServiceManagement.blesshelper
com.apple.ServiceManagement.daemons.modify
com.apple.backgroundtaskmanagement.manage-daemons
com.apple.system-extensions.admin
com.apple.tcc.util.admin
com.apple.trust-settings.admin
com.apple.SoftwareUpdate.modify-settings
com.apple.SoftwareUpdate.scan
com.apple.activitymonitor.kill
com.apple.security.assessment.update
com.apple.XType.fontmover.install
com.apple.XType.fontmover.remove
com.apple.XType.fontmover.restore"

PREFIX=com.vkpdeveloper.calmos
SELFTEST=$PREFIX.selftest
PLUGIN_DIR=/Library/Security/SecurityAgentPlugins
PLUGIN=$PLUGIN_DIR/CalmOSAuth.bundle
STATE="/Library/Application Support/CalmOS/auth"
BACKUPS="$STATE/backup"
MECHANISMS='<array><string>CalmOSAuth:approve,privileged</string><string>builtin:authenticate,privileged</string><string>CalmOSAuth:done,privileged</string></array>'

bundle=${1:?bundle path}
key=${2:?phone key}
shift 2
named=${*:-}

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
# authd now and then refuses a write when many come close together, so a
# write is tried a few times before it counts as refused.
db_write() {
  n=0
  until security authorizationdb write "$1" < "$2" > "$work/write.log" 2>&1; do
    n=$((n + 1))
    [ $n -lt 4 ] || { sed "s/^/  $1: /" "$work/write.log" >&2; return 1; }
    sleep $n
  done
}
db_remove() { security authorizationdb remove "$1" > /dev/null 2>&1 || true; }
value() { plutil -extract "$1" raw -o - "$2" 2>/dev/null || true; }
drop() {
  file=$1
  shift
  for k in "$@"; do plutil -remove "$k" "$file" > /dev/null 2>&1 || true; done
}
ours() { grep -q "$PREFIX.phone." "$1"; }

# Writes rule $2 of kind $1 (phone or orig) under a name taken from what it
# says, once per install, and prints the name. Rights that are alike (most
# of System Settings) share one, which keeps the new rules few.
shared_rule() {
  plutil -convert xml1 "$2"
  name="$PREFIX.$1.$(shasum -a 256 "$2" | cut -c1-12)"
  if ! grep -qx "$name" "$work/written"; then
    db_read "$name" "$work/have.plist" || db_write "$name" "$2" || return 1
    echo "$name" >> "$work/written"
  fi
  echo "$name"
}

# Our rules that no right points at any more: from #259, which named them
# after each right, or left by a right macOS refused. Rules authd holds
# with no delegate pointing at them are listed from its own table.
sweep() {
  sqlite3 -readonly /var/db/auth.db "select name from rules where name like '$PREFIX.%' and name != '$SELFTEST' and id not in (select d_id from delegates_map)" 2>/dev/null |
    while read -r n; do db_remove "$n"; done
}

restore_changed() {
  for r in $changed; do
    # Never wrapped (macOS refused the change): it is as it was already.
    if db_read "$r" "$work/check.plist" && ! ours "$work/check.plist"; then
      continue
    fi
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
  done
  sweep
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

# Every right in the database, or FALLBACK_RIGHTS when it cannot be listed.
# Rights are type 1 in authd's own table; reading it changes nothing.
all_rights() {
  if command -v sqlite3 > /dev/null 2>&1 &&
     sqlite3 -readonly /var/db/auth.db "select name from rules where type = 1 order by name" > "$work/names" 2>/dev/null &&
     [ -s "$work/names" ]; then
    cat "$work/names"
  else
    echo "$FALLBACK_RIGHTS"
  fi
}

# Rights never wrapped: the database's own guards, sign-in and the lock
# screen, FileVault, anything of ours, and prefix rights (a name ending in
# "."), whose asked-for names can hold any text.
skipped() {
  case "$1" in
    "" | *. | config.* | system.login.* | system.csfde.* | system.restart | system.shutdown | "$PREFIX".* | ci.calmos.*) return 0 ;;
  esac
  return 1
}

# The definition of rule or right $1 in a file, read once. For a right we
# wrapped before, the backup is its definition.
cached() {
  f="$work/db/$1.plist"
  if [ ! -f "$f" ]; then
    mkdir -p "$work/db"
    db_read "$1" "$f" || { rm -f "$f"; return 1; }
    if ours "$f" && [ -f "$BACKUPS/$1.plist" ]; then cp "$BACKUPS/$1.plist" "$f"; fi
  fi
  echo "$f"
}

# A user rule the phone can stand in for: an administrator typing their
# password and nothing more. Not one that hands the password out
# (extract-password), wants it typed (password-only), wants an Apple-signed
# caller or an entitlement too, or asks no one (authenticate-user false).
phone_can_answer() {
  [ "$(value class "$1")" = user ] &&
    [ "$(value group "$1")" = admin ] &&
    [ "$(value authenticate-user "$1")" != false ] &&
    [ "$(value password-only "$1")" != true ] &&
    [ "$(value extract-password "$1")" != true ] &&
    [ "$(value require-apple-signed "$1")" != true ] &&
    [ "$(value entitled "$1")" != true ]
}

# Ways into a right that never ask anyone: they go ahead of the phone, so
# root, an entitled caller or an admin who needs no password are not asked
# on the phone either.
asks_no_one() {
  case "$1" in
    is-root | entitled | on-console | is-admin | is-admin-nonshared | is-session-owner | entitled-admin | \
    entitled-admin-nonshared | entitled-session-owner | is-appstore | entitled-appstore | is-developer | \
    is-webdeveloper | is-lpadmin | allow) return 0 ;;
  esac
  g=$(cached "$1") || return 1
  [ "$(value class "$g")" = user ] && [ "$(value authenticate-user "$g")" = false ]
}

# "Any one of" these is enough: a rule with k-of-n 1, or with one delegate.
any_one_of() {
  [ "$(value class "$1")" = rule ] || return 1
  [ "$(value k-of-n "$1")" = 1 ] && return 0
  plutil -extract rule.0 raw -o - "$1" > /dev/null 2>&1 && ! plutil -extract rule.1 raw -o - "$1" > /dev/null 2>&1
}

# For rule or right $1: prints "first <name>" for each way in that asks no
# one, then "user <name>" for the user rule the phone answers in its place,
# and succeeds, when that user rule alone is enough for $1. That is what
# keeps the phone from being easier than the password: the phone rule is
# that user rule with the phone in front of the password check, and "any
# one of" all the way down means the user rule alone would have let the
# caller in. A rule that wants two things at once (k-of-n 2, such as an
# entitlement and a password) is never wrapped. Each call runs in its own
# subshell, so its variables are its own.
wrappable() {
  f=$(cached "$1") || return 1
  if phone_can_answer "$f"; then
    [ "$(value allow-root "$f")" = true ] && echo "first is-root"
    echo "user $1"
    return 0
  fi
  any_one_of "$f" || return 1
  i=0
  while d=$(plutil -extract "rule.$i" raw -o - "$f" 2>/dev/null); do
    i=$((i + 1))
    if asks_no_one "$d"; then
      echo "first $d"
      continue
    fi
    if found=$(wrappable "$d"); then
      echo "$found"
      return 0
    fi
  done
  return 1
}

# The prompts people meet most come first, in case macOS stops taking changes.
if [ -n "$named" ]; then rights=$named; else rights=$({ echo "$FALLBACK_RIGHTS"; all_rights; } | awk 'NF && !seen[$0]++'); fi

wrapped=0
stopped=""
: > "$work/wrapped"
: > "$work/written"
: > "$work/recorded"
for r in $rights; do
  kept=0
  skipped "$r" && continue
  if ! db_read "$r" "$work/current.plist"; then
    echo "skip $r: not on this macOS"
    continue
  fi
  if ours "$work/current.plist" && [ ! -f "$BACKUPS/$r.plist" ]; then
    echo "skip $r: wrapped but no backup" >&2
    continue
  fi
  if ! plan=$(wrappable "$r"); then
    [ -n "$named" ] && echo "skip $r: the phone cannot stand in for its password"
    continue
  fi
  user=$(echo "$plan" | sed -n 's/^user //p')
  [ -n "$user" ] || continue

  # 4. Back up R as it is now, unless it is already our wrapper (a reinstall).
  if ! ours "$work/current.plist"; then
    cp "$work/current.plist" "$BACKUPS/$r.plist"
    chmod 600 "$BACKUPS/$r.plist"
  fi
  cp "$BACKUPS/$r.plist" "$work/original.plist"
  cp "$(cached "$user")" "$work/user.plist"

  changed="$changed $r"

  # 5. The phone rule: the user rule it stands in for (same timeout and
  #    sharing, so it reuses an earlier password exactly when R would),
  #    answered by the phone, then checked by macOS as a typed password is.
  cp "$work/user.plist" "$work/phone.plist"
  drop "$work/phone.plist" created modified version comment allow-root entitled entitled-group \
    vpn-entitled-group session-owner mechanisms rule k-of-n default-prompt default-button tries \
    authenticate-user password-only
  plutil -replace class -string user "$work/phone.plist"
  plutil -replace group -string admin "$work/phone.plist"
  plutil -insert tries -integer 1 "$work/phone.plist"
  plutil -insert authenticate-user -bool true "$work/phone.plist"
  plutil -insert mechanisms -xml "$MECHANISMS" "$work/phone.plist"
  plutil -insert comment -string "CalmOS: an admin prompt answered with a fingerprint on the paired phone." "$work/phone.plist"
  if ! phone=$(shared_rule phone "$work/phone.plist"); then
    echo "stop at $r: macOS takes no more new rules" >&2
    stopped=$r
    changed=$(echo "$changed" | tr ' ' '\n' | grep -vx "$r" | tr '\n' ' ')
    ours "$work/current.plist" || rm -f "$BACKUPS/$r.plist"
    break
  fi

  # 6. An exact copy of R, the password fallback.
  cp "$work/original.plist" "$work/orig.plist"
  drop "$work/orig.plist" created modified version comment
  if ! orig=$(shared_rule orig "$work/orig.plist"); then
    echo "stop at $r: macOS takes no more new rules" >&2
    stopped=$r
    changed=$(echo "$changed" | tr ' ' '\n' | grep -vx "$r" | tr '\n' ' ')
    ours "$work/current.plist" || rm -f "$BACKUPS/$r.plist"
    break
  fi

  # 7. R becomes "any one of": the ways in that ask no one, the phone, the copy of R.
  delegates=""
  for d in $(echo "$plan" | sed -n 's/^first //p'); do
    case "$delegates" in *"<string>$d</string>"*) ;; *) delegates="$delegates<string>$d</string>" ;; esac
  done
  delegates="$delegates<string>$phone</string><string>$orig</string>"
  cp "$work/original.plist" "$work/wrapper.plist"
  drop "$work/wrapper.plist" created modified comment allow-root authenticate-user group mechanisms \
    rule k-of-n session-owner shared timeout tries entitled entitled-group vpn-entitled-group \
    extract-password password-only require-apple-signed securetokenuser
  plutil -replace class -string rule "$work/wrapper.plist"
  plutil -insert k-of-n -integer 1 "$work/wrapper.plist"
  plutil -insert rule -xml "<array>$delegates</array>" "$work/wrapper.plist"
  plutil -insert comment -string "CalmOS: $r with the phone first, then the password as before. Undo: $STATE/uninstall-mac-auth.sh" "$work/wrapper.plist"
  if ours "$work/current.plist" &&
     [ "$(plutil -extract rule xml1 -o - "$work/current.plist" 2>/dev/null)" = "$(plutil -extract rule xml1 -o - "$work/wrapper.plist")" ]; then
    : # Wrapped just so already (installing again): nothing to write.
  elif ! db_write "$r" "$work/wrapper.plist"; then
    db_read "$r" "$work/check.plist" || { echo "Could not wrap $r, and cannot read it" >&2; exit 1; }
    if ! ours "$work/check.plist"; then
      # macOS keeps some rights as they are (authd refuses the write even
      # for root): leave this one exactly so. sweep takes out what was added for it.
      ours "$work/current.plist" || rm -f "$BACKUPS/$r.plist"
      changed=$(echo "$changed" | tr ' ' '\n' | grep -vx "$r" | tr '\n' ' ')
      echo "skip $r: macOS does not let it be changed"
      continue
    fi
    # Its wrapper from before is still in place, with the rules it points at: keep it.
    echo "kept the earlier wrapper of $r" >&2
    kept=1
  fi

  # 8. Read it back: authd must hold our wrapper now.
  db_read "$r" "$work/check.plist" && ours "$work/check.plist" || { echo "$r did not take the change" >&2; exit 1; }
  wrapped=$((wrapped + 1))
  echo "$r" >> "$work/wrapped"
  # A wrapper kept from an older install may point at a phone rule without CalmOSAuth:done.
  [ "$kept" = 1 ] || echo "$r" >> "$work/recorded"
  echo "wrapped $r (password check from $user)"
done

[ "$wrapped" -gt 0 ] || { echo "No admin prompt on this macOS could be given to the phone" >&2; exit 1; }

db_remove "$SELFTEST"
sweep
cp "$(dirname "$0")/uninstall-mac-auth.sh" "$STATE/uninstall-mac-auth.sh"
chown root:wheel "$STATE/uninstall-mac-auth.sh"
chmod 755 "$STATE/uninstall-mac-auth.sh"
# What the app reads to show whether this is on and current.
install -o root -g wheel -m 644 "$work/wrapped" "$STATE/rights"
install -o root -g wheel -m 644 "$work/recorded" "$STATE/recorded"
echo "$VERSION" > "$work/version"
install -o root -g wheel -m 644 "$work/version" "$STATE/version"
if [ -n "$stopped" ]; then
  echo "$stopped" > "$work/stopped"
  install -o root -g wheel -m 644 "$work/stopped" "$STATE/stopped"
else
  rm -f "$STATE/stopped"
fi
changed=""
if [ -n "$stopped" ]; then
  echo "admin prompts with phone are on ($wrapped rights; macOS stopped taking new rules at $stopped)"
else
  echo "admin prompts with phone are on ($wrapped rights)"
fi
