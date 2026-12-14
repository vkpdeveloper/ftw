#!/bin/sh
# For a throwaway macOS CI runner only, never a real Mac: installs the
# CalmOSAuth plugin and wraps the admin rights, checks that authd loads the
# plugin and that a "no" from it falls through to the next delegate rather
# than failing the right, then uninstalls and checks every right is back as
# it was. Run as root from native/pam_calmos after `make mac`.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -n "${CI:-}" ] || { echo "This changes the authorization database; it is for CI runners only" >&2; exit 1; }
user=${SUDO_USER:?run with sudo}

bundle=build/mac/CalmOSAuth.bundle
work=$(mktemp -d)
RIGHTS="system.preferences system.preferences.sharing system.preferences.network system.preferences.security
system.preferences.datetime system.preferences.energysaver system.preferences.printing system.preferences.softwareupdate
system.preferences.startupdisk system.preferences.timemachine system.services.systemconfiguration.network
system.privilege.admin system.install.software"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

snapshot() {
  mkdir -p "$1"
  for r in $RIGHTS; do
    if security authorizationdb read "$r" > "$1/$r.plist" 2>/dev/null; then
      plutil -remove created "$1/$r.plist" > /dev/null 2>&1 || true
      plutil -remove modified "$1/$r.plist" > /dev/null 2>&1 || true
      plutil -convert xml1 "$1/$r.plist"
    else
      rm -f "$1/$r.plist"
    fi
  done
}

# authorize as the runner's user, without interaction: prints authd's status.
as_user() {
  sudo -u "$user" security authorize "$1" 2>&1 | tr -d '\n' || true
}

write_right() {
  printf '%s' "$2" > "$work/right.plist"
  security authorizationdb write "$1" < "$work/right.plist" > /dev/null 2>&1 || fail "could not write $1"
}

key=$(openssl ecparam -name prime256v1 -genkey -noout | openssl ec -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')

snapshot "$work/before"
sharing_before=$(as_user system.preferences.sharing)
echo "before: system.preferences.sharing as $user without interaction -> $sharing_before"

sh install-mac-auth.sh "$bundle" "$key"
test -f /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle/Contents/MacOS/CalmOSAuth || fail "plugin not installed"
test -f /etc/calmos/auth.conf || fail "conf not written"
test -x "/Library/Application Support/CalmOS/auth/uninstall-mac-auth.sh" || fail "uninstaller not kept"
if security authorizationdb read com.vkpdeveloper.calmos.selftest > /dev/null 2>&1; then fail "self-test right left behind"; fi

for r in $RIGHTS; do
  [ -f "$work/before/$r.plist" ] || continue
  security authorizationdb read "$r" > "$work/now.plist" 2>/dev/null || fail "$r gone"
  grep -q "com.vkpdeveloper.calmos.phone.$r<" "$work/now.plist" || fail "$r not wrapped"
  security authorizationdb read "com.vkpdeveloper.calmos.orig.$r" > /dev/null 2>&1 || fail "no copy of $r"
  security authorizationdb read "com.vkpdeveloper.calmos.phone.$r" > "$work/phone.plist" 2>/dev/null || fail "no phone rule for $r"
  grep -q "CalmOSAuth:approve,privileged" "$work/phone.plist" || fail "phone rule for $r has no plugin"
done
echo "every right is wrapped"

# Root still gets the rights that allowed root, with no prompt.
security authorize system.privilege.admin > /dev/null 2>&1 || fail "root lost system.privilege.admin"
security authorize system.preferences.sharing > /dev/null 2>&1 || fail "root lost system.preferences.sharing"

# The user without interaction gets the same answer as before: the phone rule
# saying no does not turn into an internal error.
sharing_after=$(as_user system.preferences.sharing)
echo "after: system.preferences.sharing as $user without interaction -> $sharing_after"
[ "$sharing_after" = "$sharing_before" ] || fail "the wrapped right answers differently"
case "$sharing_after" in *-60008*) fail "internal error from a wrapped right" ;; esac

# authd loads the plugin and its approve mechanism says no (no app, no phone):
# -60005 (denied), never -60008 (internal).
write_right ci.calmos.approve '<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><dict><key>class</key><string>evaluate-mechanisms</string><key>mechanisms</key><array><string>CalmOSAuth:approve,privileged</string></array><key>tries</key><integer>1</integer></dict></plist>'
approve=$(security authorize ci.calmos.approve 2>&1 | tr -d '\n' || true)
echo "approve alone -> $approve"
case "$approve" in *-60005*) ;; *) fail "approve should deny with -60005" ;; esac

# Its "no" moves a k-of-n rule on to the next delegate.
write_right ci.calmos.fallback '<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><dict><key>class</key><string>rule</string><key>k-of-n</key><integer>1</integer><key>rule</key><array><string>ci.calmos.approve</string><string>allow</string></array></dict></plist>'
security authorize ci.calmos.fallback > /dev/null 2>&1 || fail "a no from the plugin did not fall through to the next delegate"
echo "a no from the plugin falls through"
security authorizationdb remove ci.calmos.fallback > /dev/null 2>&1 || true
security authorizationdb remove ci.calmos.approve > /dev/null 2>&1 || true

# Installing again changes nothing more and keeps the first backups.
sh install-mac-auth.sh "$bundle" "$key"
security authorizationdb read system.preferences.sharing > "$work/again.plist" 2>/dev/null
[ "$(grep -c "com.vkpdeveloper.calmos.phone.system.preferences.sharing<" "$work/again.plist")" = 1 ] || fail "wrapped twice"

sh uninstall-mac-auth.sh
snapshot "$work/after"
for r in $RIGHTS; do
  if [ -f "$work/before/$r.plist" ]; then
    cmp -s "$work/before/$r.plist" "$work/after/$r.plist" || { diff "$work/before/$r.plist" "$work/after/$r.plist" || true; fail "$r not restored exactly"; }
    if security authorizationdb read "com.vkpdeveloper.calmos.orig.$r" > /dev/null 2>&1; then fail "copy of $r left behind"; fi
    if security authorizationdb read "com.vkpdeveloper.calmos.phone.$r" > /dev/null 2>&1; then fail "phone rule for $r left behind"; fi
  fi
done
test ! -e /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle || fail "plugin left behind"
test ! -e /etc/calmos/auth.conf || fail "conf left behind"
test ! -e "/Library/Application Support/CalmOS/auth" || fail "state left behind"
[ "$(as_user system.preferences.sharing)" = "$sharing_before" ] || fail "system.preferences.sharing answers differently after uninstall"
rm -rf "$work"
echo "install, fall-through and exact restore all check out"
