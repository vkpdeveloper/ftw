#!/usr/bin/env bash

set -euo pipefail

tag="${1:?Usage: release-metadata.sh <tag>}"
normalized_tag="$(printf '%s' "$tag" | tr '[:upper:]' '[:lower:]')"

channel="Preview"
prerelease="true"

case "$normalized_tag" in
  *nightly*)
    channel="Nightly"
    ;;
  *canary*)
    channel="Canary"
    ;;
  *alpha*)
    channel="Alpha"
    ;;
  *beta*|*β*)
    channel="Beta"
    ;;
  *-rc*|*.rc*|*_rc*|rc[0-9]*)
    channel="Release Candidate"
    ;;
  *snapshot*)
    channel="Snapshot"
    ;;
  *preview*)
    channel="Preview"
    ;;
  *-dev*|*.dev*|*_dev*|dev[0-9]*)
    channel="Development"
    ;;
  *)
    if [[ "$normalized_tag" =~ ^v?[0-9]+\.[0-9]+\.[0-9]+(\+[0-9a-z.-]+)?$ ]]; then
      channel="Stable"
      prerelease="false"
    fi
    ;;
esac

safe_tag="$(printf '%s' "$tag" | sed -E 's/[^A-Za-z0-9._-]+/-/g; s/^-+//; s/-+$//')"
if [[ -z "$safe_tag" ]]; then
  safe_tag="tag"
fi

if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  {
    printf 'channel=%s\n' "$channel"
    printf 'prerelease=%s\n' "$prerelease"
    printf 'safe_tag=%s\n' "$safe_tag"
    printf 'title=CalmOS %s - %s\n' "$channel" "$tag"
  } >> "$GITHUB_OUTPUT"
else
  printf 'channel=%s\n' "$channel"
  printf 'prerelease=%s\n' "$prerelease"
  printf 'safe_tag=%s\n' "$safe_tag"
  printf 'title=CalmOS %s - %s\n' "$channel" "$tag"
fi
