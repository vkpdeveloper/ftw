#!/usr/bin/env bash

set -euo pipefail

current_tag="${1:?Usage: next-release-tag.sh <stable-version-tag>}"

if [[ ! "$current_tag" =~ ^v?([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
  echo "Expected a stable semantic version tag, received: $current_tag" >&2
  exit 1
fi

major="${BASH_REMATCH[1]}"
minor="${BASH_REMATCH[2]}"
patch="${BASH_REMATCH[3]}"

printf 'v%s.%s.%s\n' "$major" "$minor" "$((10#$patch + 1))"
