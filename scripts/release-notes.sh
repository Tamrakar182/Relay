#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
awk -v v="$1" '/^## /{on = ($2 == v); next} on' CHANGELOG.md | grep . || { echo "CHANGELOG.md has nothing for $1" >&2; exit 1; }
cat <<END

**Android:** open relay-$1.apk on the phone.

**Mac (Apple silicon):** open the .dmg and drag Relay to Applications. It isn't notarized by Apple, so macOS refuses to open it at first: go to System Settings, Privacy & Security, and choose Open Anyway. The Mac files are added a little after the Android app.

**iPhone and iPad (iOS 15 or later):** install the .ipa with AltStore, SideStore or Sideloadly: https://github.com/Tamrakar182/Relay/blob/main/docs/INSTALL_IOS.md. It is added a little after the Android app.

**Command line and MCP server:** both need Java 21 and, for now, a Mac with Apple silicon.
END
