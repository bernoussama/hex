#!/usr/bin/env bash
# fork-manifest.sh <dist> <notes.txt> [previous dev-notes.json]: writes <dist>/dev.json, the release manifest Hex's
# updater follows (src/updater/protocol.rs), and <dist>/dev-notes.json, what Restart to update lists. <dist> holds
# hex-<version>-linux-x64 and its .sig (sign-linux.sh); notes.txt has one change a line.
# HEX_VERSION names the build, REPO the fork and TAG the GitHub release its files are on.
. "$(dirname "$0")/lib.sh"

dist=$1 notes=$2 previous=${3:-}
: "${HEX_VERSION:?Set HEX_VERSION}" "${REPO:?Set REPO}" "${TAG:?Set TAG}"
file="hex-$HEX_VERSION-linux-x64"
at=$(date -u +%Y-%m-%dT%H:%M:%SZ)
# The updater only takes files from the manifest's own host, named by path.
jq -n --arg version "$HEX_VERSION" --arg at "$at" --arg base "/$REPO/releases/download/$TAG/$file" \
  --arg page "https://github.com/$REPO/releases/tag/$TAG" --argjson sequence "${HEX_VERSION##*-}" \
  --argjson size "$(wc -c < "$dist/$file")" --arg sha "$(sha256 "$dist/$file" | cut -c1-64)" \
  --arg sig "$(sha256 "$dist/$file.sig" | cut -c1-64)" \
  '{schema: 1, app: "hex", artifact: "desktop", channel: "dev", sequence: $sequence, published_at: $at,
    release: {version: $version, rollout_percent: 100, notes_url: $page, distributions: [{kind: "direct"}],
      targets: {"linux-x64": {url: $base, size: $size, sha256: $sha},
        "linux-x64-sig": {url: ($base + ".sig"), size: 64, sha256: $sig}}}}' > "$dist/dev.json"
[ -n "$previous" ] || { previous=$(mktemp); echo '{"builds": []}' > "$previous"; }
jq -R . "$notes" | jq -s --arg version "$HEX_VERSION" --arg at "$at" --arg page "https://github.com/$REPO/releases/tag/$TAG" \
  --slurpfile previous "$previous" \
  '{schema: 1, builds: ([{version: $version, published_at: $at, items: map({title: ., url: $page})}]
    + [$previous[0].builds[] | select(.version != $version)])[:30]}' > "$dist/dev-notes.json"
