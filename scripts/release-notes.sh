#!/usr/bin/env bash
# Prints a version's part of CHANGELOG.md, followed by how to install.
#   scripts/release-notes.sh 0.1.0
set -euo pipefail
cd "$(dirname "$0")/.."
awk -v v="$1" '/^## /{on = ($2 == v); next} on' CHANGELOG.md | grep . || { echo "CHANGELOG.md has nothing for $1" >&2; exit 1; }
cat <<END

**Mac (Apple silicon):** open the .dmg and drag Relay to Applications. It isn't notarized by Apple, so the first time macOS refuses to open it: go to System Settings, Privacy & Security, and choose Open Anyway.

**Command line and MCP server:** both need Java 21.

SHA256SUMS lists the files' checksums.
END
