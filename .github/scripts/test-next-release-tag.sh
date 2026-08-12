#!/usr/bin/env bash

set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
version_script="$script_dir/next-release-tag.sh"

assert_next_tag() {
  local current_tag="$1"
  local expected_tag="$2"
  local actual_tag

  actual_tag="$($version_script "$current_tag")"
  if [[ "$actual_tag" != "$expected_tag" ]]; then
    printf 'Expected %s after %s, received %s\n' "$expected_tag" "$current_tag" "$actual_tag" >&2
    exit 1
  fi
}

assert_next_tag "v0.0.10" "v0.0.11"
assert_next_tag "1.2.3" "v1.2.4"
assert_next_tag "v2.7.009" "v2.7.10"

if "$version_script" "v1.2.3-beta.1" >/dev/null 2>&1; then
  echo "Prerelease tags must not be accepted as stable release versions." >&2
  exit 1
fi

printf 'Automatic release version tests passed.\n'
