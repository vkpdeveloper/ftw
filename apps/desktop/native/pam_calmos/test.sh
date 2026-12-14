#!/bin/sh
# Signs with a key OpenSSL makes, the way the phone signs with its Keystore key
# (ECDSA P-256, SHA-256, DER), and checks the module's verify agrees.
set -eu
test_core="$1"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

openssl ecparam -name prime256v1 -genkey -noout -out "$work/key.pem" 2>/dev/null
key=$(openssl ec -in "$work/key.pem" -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')
printf 'calmos-sudo-v1\nTm9uY2U=\nvaibhav\nmac\nsudo brew services restart postgres' > "$work/message"
openssl dgst -sha256 -sign "$work/key.pem" -out "$work/sig" "$work/message"

expect() {
  got=$("$test_core" verify "$1" "$2" "$3")
  if [ "$got" != "$4" ]; then
    echo "verify $2: expected $4, got $got" >&2
    exit 1
  fi
}

expect "$key" "$work/message" "$work/sig" OK
# Another command under the same signature.
printf 'calmos-sudo-v1\nTm9uY2U=\nvaibhav\nmac\nsudo rm -rf /' > "$work/other"
expect "$key" "$work/other" "$work/sig" BAD
# Another phone's key.
openssl ecparam -name prime256v1 -genkey -noout -out "$work/key2.pem" 2>/dev/null
key2=$(openssl ec -in "$work/key2.pem" -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')
expect "$key2" "$work/message" "$work/sig" BAD
# What the phone signs for one of macOS's administrator prompts.
printf 'calmos-auth-v1\nTm9uY2U=\nvaibhav\nmac\nsystem.preferences.sharing\n/System/Applications/System Settings.app' > "$work/auth"
openssl dgst -sha256 -sign "$work/key.pem" -out "$work/auth.sig" "$work/auth"
expect "$key" "$work/auth" "$work/auth.sig" OK
# The same approval does not stretch to another right.
printf 'calmos-auth-v1\nTm9uY2U=\nvaibhav\nmac\nsystem.privilege.admin\n/System/Applications/System Settings.app' > "$work/auth2"
expect "$key" "$work/auth2" "$work/auth.sig" BAD
# Nor does a sudo approval count as an admin-prompt one.
expect "$key" "$work/auth" "$work/sig" BAD
echo "verify tests passed"
