#!/usr/bin/env zsh

set -euo pipefail

SCRIPT_DIR="${0:A:h}"
cd "$SCRIPT_DIR"

APK_PATH="${APK_PATH:-$SCRIPT_DIR/app/build/outputs/apk/full/release/app-full-release.apk}"

echo "Building release APK (full flavor)..."
./gradlew :app:assembleFullRelease

if [[ ! -f "$APK_PATH" ]]; then
  echo "Release APK not found at: $APK_PATH" >&2
  exit 1
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found in PATH" >&2
  exit 1
fi

# Pick any connected device (ADB_SERIAL overrides).
adb_serial="${ADB_SERIAL:-$(
  adb devices | awk 'NR > 1 && $2 == "device" { print $1; exit }'
)}"

if [[ -z "$adb_serial" ]]; then
  echo "No ADB device connected" >&2
  exit 1
fi

echo "Installing $(basename "$APK_PATH") on ADB device $adb_serial..."
adb install -r "$APK_PATH"
echo "Install complete."
