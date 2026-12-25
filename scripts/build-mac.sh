#!/usr/bin/env bash
# Builds the release files that need a Mac into build/release: the DMG, the
# command-line tool, the MCP server and the SDK. Run on an Apple silicon Mac after
#   scripts/build-native.sh macos-arm64 android-arm64 android-x86_64
# with a JDK such as Temurin. Homebrew's can't make an app that runs elsewhere.
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(scripts/version.sh)
out=build/release
for f in transport/relaynet/native/macos-arm64/librelaynet.dylib transport/relaynet/src/androidMain/jniLibs/{arm64-v8a,x86_64}/librelaynet.so; do
  [[ -f $f ]] || { echo "missing $f: run scripts/build-native.sh first" >&2; exit 1; }
done
rm -rf "$out" build/repo
mkdir -p "$out"
./gradlew :apps:cli:distZip :apps:mcp:distZip :apps:relay:desktop:packageDmg publishAllPublicationsToLocalRepository

cp apps/relay/desktop/build/compose/binaries/main/dmg/Relay-*.dmg "$out/relay-$version-mac-arm64.dmg"
cp apps/cli/build/distributions/relay-"$version".zip "$out/relay-cli-$version-mac-arm64.zip"
cp apps/mcp/build/distributions/relay-mcp-"$version".zip "$out/relay-mcp-$version-mac-arm64.zip"
# The SDK, as a Maven repository in a folder.
cp LICENSE apps/THIRD_PARTY_LICENSES.txt build/repo/
(cd build/repo && zip -qr "../release/relay-sdk-$version.zip" .)
(cd "$out" && shasum -a 256 -- * > SHA256SUMS-mac.txt && cat SHA256SUMS-mac.txt)
