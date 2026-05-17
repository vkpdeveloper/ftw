#!/usr/bin/env zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

APK_PATH="${APK_PATH:-$SCRIPT_DIR/app/build/outputs/apk/release/app-release.apk}"
ADB_MODEL="${ADB_MODEL:-A063}"

echo "Building release APK..."
./gradlew assembleRelease

if [[ ! -f "$APK_PATH" ]]; then
  echo "Release APK not found at: $APK_PATH" >&2
  exit 1
fi

adb_serial=""
if command -v adb >/dev/null 2>&1; then
  adb_serial="$(
    adb devices -l | awk -v model="$ADB_MODEL" '
      $2 == "device" && index($0, "model:" model) { print $1; exit }
    '
  )"
fi

if [[ -z "$adb_serial" ]]; then
  echo "No ADB device with model $ADB_MODEL found" >&2
  exit 1
fi

echo "Installing $(basename "$APK_PATH") on ADB device $adb_serial ($ADB_MODEL)..."
adb -s "$adb_serial" install -r "$APK_PATH"
echo "Install complete."
