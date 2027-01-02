#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "$1" >&2; exit 1; }
[[ $(uname -sm) == "Darwin arm64" ]] || fail "This needs a Mac with Apple silicon and Xcode."
version=$(scripts/version.sh)
IFS=. read -r major minor patch <<< "${version%%-*}"
code=$((major * 10000 + minor * 100 + patch))
out=build/ios/release
app=build/ios/derived/Build/Products/Release-iphoneos/Relay.app
ipa=$out/relay-$version.ipa
[[ -f transport/relaynet/native/ios-arm64/librelaynet.a ]] || fail "missing the iPhone engine: run scripts/build-native.sh ios-arm64 first"
rm -rf "$out" "$app"
mkdir -p "$out/Payload"

xcodebuild -quiet -project apps/relay/ios/Relay.xcodeproj -scheme Relay -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath build/ios/derived \
  CODE_SIGNING_ALLOWED=NO MARKETING_VERSION="$version" CURRENT_PROJECT_VERSION="$code" build

[[ $(plutil -extract CFBundleShortVersionString raw "$app/Info.plist") == "$version" ]] || fail "The app doesn't say it is $version."
[[ -f $app/PrivacyInfo.xcprivacy ]] || fail "PrivacyInfo.xcprivacy is missing."
[[ -n $(find "$app/compose-resources" -type f -print -quit) ]] || fail "The app's fonts and texts are missing."
cp LICENSE apps/THIRD_PARTY_LICENSES.txt "$app/"

ditto "$app" "$out/Payload/Relay.app"
(cd "$out" && zip -qryX "$(basename "$ipa")" Payload)
rm -r "$out/Payload"
unzip -tq "$ipa"
python3 scripts/altstore.py "$ipa" "$app/Info.plist" > "$out/altstore.json"
(cd "$out" && shasum -a 256 -- *.ipa > SHA256SUMS-ios.txt)
ls -l "$out"
