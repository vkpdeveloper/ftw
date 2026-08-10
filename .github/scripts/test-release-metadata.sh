#!/usr/bin/env bash

set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
metadata_script="$script_dir/release-metadata.sh"

assert_metadata() {
  local tag="$1"
  local expected_channel="$2"
  local expected_prerelease="$3"
  local output

  output="$(mktemp)"
  GITHUB_OUTPUT="$output" "$metadata_script" "$tag"

  grep -Fxq "channel=$expected_channel" "$output"
  grep -Fxq "prerelease=$expected_prerelease" "$output"

  rm -f "$output"
}

assert_metadata "v1.2.3" "Stable" "false"
assert_metadata "1.2.3" "Stable" "false"
assert_metadata "v1.2.3+build.7" "Stable" "false"
assert_metadata "nightly-2026.08.10" "Nightly" "true"
assert_metadata "v1.2.3-alpha.1" "Alpha" "true"
assert_metadata "v1.2.3-beta.2" "Beta" "true"
assert_metadata "v1.2.3-rc.1" "Release Candidate" "true"
assert_metadata "v1.2.3-canary" "Canary" "true"
assert_metadata "v1.2.3-dev.4" "Development" "true"
assert_metadata "v1.2.3-preview" "Preview" "true"
assert_metadata "release/custom" "Preview" "true"

printf 'Release metadata tests passed.\n'
