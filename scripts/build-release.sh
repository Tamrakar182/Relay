#!/usr/bin/env bash
# Builds the files of a release into build/release. Run on an Apple silicon Mac
# after scripts/build-native.sh macos-arm64 android-arm64 android-x86_64.
#
# The Android app is included only if ANDROID_KEYSTORE names a signing key, with
# ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(scripts/version.sh)
out=build/release
for f in transport/relaynet/native/macos-arm64/librelaynet.dylib transport/relaynet/src/androidMain/jniLibs/{arm64-v8a,x86_64}/librelaynet.so; do
  [[ -f $f ]] || { echo "missing $f: run scripts/build-native.sh first" >&2; exit 1; }
done
rm -rf "$out" build/repo
mkdir -p "$out"

tasks=(:apps:cli:distZip :apps:mcp:distZip :apps:relay:desktop:packageDmg publishAllPublicationsToLocalRepository)
if [[ -n ${ANDROID_KEYSTORE:-} ]]; then
  tasks+=(:apps:relay:android:assembleRelease)
else
  echo "No ANDROID_KEYSTORE: leaving the Android app out" >&2
fi
./gradlew "${tasks[@]}"

cp apps/cli/build/distributions/relay-"$version".zip "$out/relay-cli-$version-macos-arm64.zip"
cp apps/mcp/build/distributions/relay-mcp-"$version".zip "$out/relay-mcp-$version-macos-arm64.zip"
cp apps/relay/desktop/build/compose/binaries/main/dmg/Relay-*.dmg "$out/Relay-$version-macos-arm64.dmg"
if [[ -n ${ANDROID_KEYSTORE:-} ]]; then
  cp apps/relay/android/build/outputs/apk/release/android-release.apk "$out/Relay-$version-android.apk"
fi
# The SDK, as a Maven repository in a folder.
cp LICENSE apps/THIRD_PARTY_LICENSES.txt build/repo/
(cd build/repo && zip -qr "../release/relay-sdk-$version.zip" .)
(cd "$out" && shasum -a 256 -- * > SHA256SUMS && cat SHA256SUMS)
