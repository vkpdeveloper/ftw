#!/bin/sh
# For a throwaway macOS CI runner only, never a real Mac: installs the
# CalmOSAuth plugin and wraps the admin rights, checks that authd loads the
# plugin and that a "no" from it falls through to the next delegate rather
# than failing the right, then uninstalls and checks every right is back as
# it was. In between it runs a full approval end to end: a stand-in app on
# the user's socket answers as the phone would, and authd lets the user in
# only on a yes with the right password. That part adds a throwaway admin
# user and needs bun, as $BUN. Run as root from
# native/pam_calmos after `make mac`.
set -eu

[ "$(id -u)" = 0 ] || { echo "Run as root" >&2; exit 1; }
[ -n "${CI:-}" ] || { echo "This changes the authorization database; it is for CI runners only" >&2; exit 1; }
user=${SUDO_USER:?run with sudo}
bun=${BUN:?set BUN to the path of bun}

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

bundle=build/mac/CalmOSAuth.bundle
work=$(mktemp -d)
STATE="/Library/Application Support/CalmOS/auth"
# Every right in the database, so the snapshots catch a change to any of them.
RIGHTS=$(sqlite3 -readonly /var/db/auth.db "select name from rules where type = 1 order by name")
[ "$(printf '%s\n' "$RIGHTS" | wc -l)" -gt 50 ] || fail "could not list the rights"
# Prompts people meet every week; each must ask the phone when this macOS has it.
MUST="system.preferences system.preferences.sharing system.preferences.accounts system.preferences.security
system.privilege.admin system.install.software com.apple.desktopservices com.apple.ServiceManagement.daemons.modify
com.apple.ServiceManagement.blesshelper system.keychain.modify"

# Reads only, so several at a time: one by one, each of the five snapshots took about 6 s.
snapshot() {
  mkdir -p "$1"
  printf '%s\n' "$RIGHTS" | tr '\n' '\0' | xargs -0 -n 20 -P 6 sh -c '
    set -eu
    dir=$1
    shift
    for r; do
      if security authorizationdb read "$r" > "$dir/$r.plist" 2>/dev/null; then
        plutil -remove created "$dir/$r.plist" > /dev/null 2>&1 || true
        plutil -remove modified "$dir/$r.plist" > /dev/null 2>&1 || true
        plutil -convert xml1 "$dir/$r.plist"
      else
        rm -f "$dir/$r.plist"
      fi
    done
  ' sh "$1"
}

# authorize as the runner's user, without interaction: prints authd's status.
as_user() {
  sudo -u "$user" security authorize "$1" 2>&1 | tr -d '\n' || true
}

write_right() {
  printf '%s' "$2" > "$work/right.plist"
  security authorizationdb write "$1" < "$work/right.plist" > /dev/null 2>&1 || fail "could not write $1"
}

# The test phone's key pair: the public half is pinned, the stand-in app signs with the private half.
openssl ecparam -name prime256v1 -genkey -noout -out "$work/phone.pem" 2>/dev/null
key=$(openssl ec -in "$work/phone.pem" -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')

snapshot "$work/before"
sharing_before=$(as_user system.preferences.sharing)
echo "before: system.preferences.sharing as $user without interaction -> $sharing_before"

t0=$(date +%s)
sh install-mac-auth.sh "$bundle" "$key"
echo "installed in $(($(date +%s) - t0)) s"
test -f /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle/Contents/MacOS/CalmOSAuth || fail "plugin not installed"
test -f /etc/calmos/auth.conf || fail "conf not written"
[ "$(stat -f '%u %Lp %z' /etc/calmos/auth.key)" = "0 600 97" ] || fail "auth.key is not root-only, or not 97 bytes"
[ "$(stat -f '%u %Lp' /etc/calmos/auth.pub)" = "0 644" ] || fail "auth.pub is not root-owned and readable"
test -x "/Library/Application Support/CalmOS/auth/uninstall-mac-auth.sh" || fail "uninstaller not kept"
if security authorizationdb read com.vkpdeveloper.calmos.selftest > /dev/null 2>&1; then fail "self-test right left behind"; fi

[ "$(cat "$STATE/version")" = 3 ] || fail "no version 3 in $STATE/version"
[ "$(cat "$STATE/recorded")" = "$(cat "$STATE/rights")" ] || fail "not every wrapped right records a taken password"
[ ! -e "$STATE/stopped" ] || fail "the install says macOS stopped taking rules at $(cat "$STATE/stopped")"
WRAPPED=$(cat "$STATE/rights")
echo "wrapped $(printf '%s\n' "$WRAPPED" | wc -l | tr -d ' ') rights:"
printf '%s\n' "$WRAPPED" | sed 's/^/  /'
[ "$(printf '%s\n' "$WRAPPED" | wc -l)" -ge 25 ] || fail "too few rights wrapped"
for r in $MUST; do
  [ -f "$work/before/$r.plist" ] || { echo "  ($r is not on this macOS)"; continue; }
  printf '%s\n' "$WRAPPED" | grep -qx "$r" || fail "$r, a common admin prompt, was not wrapped"
done
# Rights that only root, the console or a signed Apple tool get are left alone.
for r in $(printf '%s\n' "$WRAPPED"); do
  case "$r" in config.* | system.login.* | system.csfde.* | system.restart | system.shutdown | com.vkpdeveloper.* | ci.calmos.*) fail "$r should not be wrapped" ;; esac
done
for r in $WRAPPED; do
  [ -f "$work/before/$r.plist" ] || fail "$r was wrapped but did not exist before"
  security authorizationdb read "$r" > "$work/now.plist" 2>/dev/null || fail "$r gone"
  phone=$(grep -o "com.vkpdeveloper.calmos.phone.[0-9a-f]*" "$work/now.plist" | head -1)
  orig=$(grep -o "com.vkpdeveloper.calmos.orig.[0-9a-f]*" "$work/now.plist" | head -1)
  [ -n "$phone" ] || fail "$r not wrapped"
  [ -n "$orig" ] || fail "$r has no copy of itself to fall back to"
  security authorizationdb read "$orig" > /dev/null 2>&1 || fail "no copy of $r"
  security authorizationdb read "$phone" > "$work/phone.plist" 2>/dev/null || fail "no phone rule for $r"
  grep -q "CalmOSAuth:approve,privileged" "$work/phone.plist" || fail "phone rule for $r has no plugin"
  grep -q "CalmOSAuth:done,privileged" "$work/phone.plist" || fail "phone rule for $r does not record a taken password"
done
echo "every right listed is wrapped, with $(sqlite3 -readonly /var/db/auth.db "select count(*) from rules where name like 'com.vkpdeveloper.calmos.%'") new rules"
snapshot "$work/installed"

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

# A full approval, end to end.
e2e=$(mktemp -d /tmp/calmos-e2e.XXXXXX)
tuser=calmosci
pw=$(openssl rand -hex 16)
sysadminctl -addUser "$tuser" -password "$pw" -admin > "$e2e/adduser.log" 2>&1 || true
dscl . -authonly "$tuser" "$pw" > /dev/null 2>&1 || { cat "$e2e/adduser.log"; fail "could not add the test user $tuser"; }
home=$(dscl . -read "/Users/$tuser" NFSHomeDirectory | awk '{print $2}')
mkdir -p "$home/Library/Application Support/CalmOS"
chown -R "$tuser:staff" "$home"
sock="$home/Library/Application Support/CalmOS/calmos-pam.sock"
cp "$work/phone.pem" "$e2e/phone.pem"
printf '%s\n' "$pw" > "$e2e/password"
printf 'not-the-password\n' > "$e2e/typed"
echo no > "$e2e/mode"
# The runner's home is closed to other users, so the stand-in app and bun go where the test user can read them.
cp "$bun" "$e2e/bun"
"$bun" build test-mac-auth-app.ts --target=bun --outfile "$e2e/app.js" > /dev/null || fail "the stand-in app did not build"
clang -Wall -Wextra -Werror -Wno-deprecated-declarations -o "$e2e/test-authorize" test_authorize.c -framework Security || fail "the test client did not build"
chmod 755 "$e2e"
chown -R "$tuser" "$e2e"
chmod 600 "$e2e/phone.pem" "$e2e/password"
sudo -u "$tuser" "$e2e/bun" "$e2e/app.js" "$sock" "$e2e/phone.pem" "$e2e/mode" "$e2e/password" > "$e2e/app.log" 2>&1 &
app=$!
trap 'kill $app 2> /dev/null || true' EXIT
i=0
while [ ! -S "$sock" ]; do
  i=$((i + 1))
  [ $i -lt 100 ] || { cat "$e2e/app.log"; fail "the stand-in app did not start"; }
  sleep 0.2
done

write_right ci.calmos.e2e '<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><dict><key>class</key><string>user</string><key>group</key><string>admin</string><key>shared</key><false/><key>authenticate-user</key><true/><key>tries</key><integer>1</integer><key>mechanisms</key><array><string>CalmOSAuth:approve,privileged</string><string>builtin:authenticate,privileged</string><string>CalmOSAuth:done,privileged</string></array></dict></plist>'

# Asks for right $2 as the test user in a login session of its own, typing password file $3,
# with the phone answering $1.
# Leaves authd's status in $status and the plugin's log lines in $e2e/plugin.log.
# macOS stores a log line a moment after it is written, so it looks a few times for the one
# this answer should give. Not finding it is for the checks after each ask to judge.
ask() {
  echo "$1" > "$e2e/mode"
  case "$1" in
    ok | wrongpw) want="phone approved $2" ;;
    badsig) want="signature does not check out for $2" ;;
    no) want="the phone said no for $2" ;;
  esac
  since=$(date '+%Y-%m-%d %H:%M:%S')
  status=$("$e2e/test-authorize" "$2" "$tuser" "$3" 2>&1 | tr -d '\n' || true)
  for _ in 1 2 3 4 5; do
    log show --start "$since" --style compact --predicate 'subsystem == "com.vkpdeveloper.calmos"' 2> /dev/null | grep -v '^Timestamp' > "$e2e/plugin.log" || true
    grep -q -e "$want" -e "no signed-in admin user" "$e2e/plugin.log" && break
    sleep 0.5
  done
  echo "phone answers $1, $2 -> $status"
  sed 's/^/  plugin: /' "$e2e/plugin.log"
}

# The typed password is wrong, so a yes can only come from the password the phone's answer carried.
ask ok ci.calmos.e2e "$e2e/typed"
# The plugin leaves how the last prompt went where the app can read it.
[ -f "$STATE/last" ] || fail "the plugin did not write $STATE/last"
[ "$(stat -f '%u %g %Lp' "$STATE/last")" = "0 80 640" ] || fail "$STATE/last is not root:admin 640"
echo "  last: $(cat "$STATE/last")"
phone_path=1
if grep -q "no signed-in admin user" "$e2e/plugin.log"; then
  # authd takes the user from the session signed in at the screen; a runner may have none.
  echo "::warning::authd gave this runner no signed-in user, so the phone's yes could not be checked here; only the fall-backs are"
  phone_path=0
else
  [ "$status" = 0 ] || { cat "$e2e/app.log"; fail "a yes from the phone with the right password was not let in"; }
  grep -q "phone approved ci.calmos.e2e" "$e2e/plugin.log" || fail "the plugin did not log the approval"
  grep -q "	ci.calmos.e2e	.*	approved	" "$STATE/last" || fail "$STATE/last does not say approved"
  echo "a yes from the phone lets the user in"
fi
ask wrongpw ci.calmos.e2e "$e2e/typed"
[ "$status" != 0 ] || fail "a wrong password from the phone got in"
# The phone said yes but macOS turned the password down: the record must not say approved.
if [ $phone_path = 1 ]; then
  echo "  last: $(cat "$STATE/last")"
  grep -q "	ci.calmos.e2e	.*	checking	" "$STATE/last" || fail "$STATE/last does not say the saved password was still being checked"
fi
ask badsig ci.calmos.e2e "$e2e/typed"
[ "$status" != 0 ] || fail "an answer signed by another key got in"
[ $phone_path = 0 ] || grep -q "signature does not check out" "$e2e/plugin.log" || fail "the plugin did not say why it refused the signature"
ask no ci.calmos.e2e "$e2e/typed"
[ "$status" != 0 ] || fail "a no from the phone got in"
[ $phone_path = 0 ] || grep -q "the phone said no" "$e2e/plugin.log" || fail "the plugin did not say the phone said no"
grep -q "	ci.calmos.e2e	.*	password	" "$STATE/last" || fail "$STATE/last does not say the last prompt went to the password"
echo "a wrong password, a stranger's signature and a no from the phone are all refused"

# With the phone saying no, the right password still opens a wrapped right, through the copy of it.
ask no system.privilege.admin "$e2e/password"
wrapped_status=$status
[ "$wrapped_status" = 0 ] || fail "the password no longer opens system.privilege.admin when the phone says no"
echo "the password still works when the phone says no"

# Real admin prompts that #259 never wrapped now ask the phone too: Finder's
# "wants to make changes", and System Settings' Users & Groups.
if [ $phone_path = 1 ]; then
  for r in com.apple.desktopservices system.preferences.accounts system.privilege.admin; do
    printf '%s\n' "$WRAPPED" | grep -qx "$r" || continue
    ask ok "$r" "$e2e/typed"
    [ "$status" = 0 ] || { cat "$e2e/app.log"; fail "a yes from the phone did not open $r"; }
    grep -q "phone approved $r" "$e2e/plugin.log" || fail "the plugin did not log the approval of $r"
  done
  echo "real admin prompts ask the phone"
fi
security authorizationdb remove ci.calmos.e2e > /dev/null 2>&1 || true
kill $app 2> /dev/null || true
sysadminctl -deleteUser "$tuser" > /dev/null 2>&1 || true

# Installing again changes nothing more and keeps the first backups.
sh install-mac-auth.sh "$bundle" "$key"
security authorizationdb read system.preferences.sharing > "$work/again.plist" 2>/dev/null
[ "$(grep -c "com.vkpdeveloper.calmos.phone." "$work/again.plist")" = 1 ] || fail "wrapped twice"
snapshot "$work/again"
for r in $WRAPPED; do
  cmp -s "$work/installed/$r.plist" "$work/again/$r.plist" || { diff "$work/installed/$r.plist" "$work/again/$r.plist" || true; fail "installing again changed $r"; }
done
[ "$(cat "$STATE/rights")" = "$WRAPPED" ] || fail "installing again wrapped a different set of rights"
echo "installing again changes nothing"

sh uninstall-mac-auth.sh
snapshot "$work/after"
for r in $RIGHTS; do
  if [ -f "$work/before/$r.plist" ]; then
    [ -f "$work/after/$r.plist" ] || fail "$r gone after uninstall"
    cmp -s "$work/before/$r.plist" "$work/after/$r.plist" || { diff "$work/before/$r.plist" "$work/after/$r.plist" || true; fail "$r not restored exactly"; }
  fi
done
left=$(sqlite3 -readonly /var/db/auth.db "select name from rules where name like 'com.vkpdeveloper.calmos.%'")
[ -z "$left" ] || fail "rules left behind: $left"
test ! -e /Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle || fail "plugin left behind"
test ! -e /etc/calmos/auth.conf || fail "conf left behind"
test ! -e /etc/calmos/auth.key || fail "auth.key left behind"
test ! -e /etc/calmos/auth.pub || fail "auth.pub left behind"
test ! -e "/Library/Application Support/CalmOS/auth" || fail "state left behind"
[ "$(as_user system.preferences.sharing)" = "$sharing_before" ] || fail "system.preferences.sharing answers differently after uninstall"
kill $app 2> /dev/null || true
rm -rf "$work" "$e2e"
echo "install, a full approval, fall-through and exact restore all check out"
