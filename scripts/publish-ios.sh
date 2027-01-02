#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
repo=Tamrakar182/Relay
version=$(scripts/version.sh)
tag=v$version
fail() { echo "$1" >&2; exit 1; }

[[ -z $(git status --porcelain) ]] || fail "There are uncommitted changes, which $tag doesn't have."
published=$(gh api "repos/$repo/commits/$tag" --jq .sha) || fail "Can't find $tag on GitHub. Push the tag first."
[[ $(git rev-parse HEAD) == "$published" ]] || fail "This isn't the code of $tag. Run: git switch --detach $tag"
files=$(gh release view "$tag" --repo "$repo" --json assets --jq '.assets[].name') || fail "There is no release $tag yet. Wait for the Release workflow."
! grep -q '\.ipa$' <<< "$files" || fail "Release $tag already has an .ipa."

scripts/build-native.sh ios-arm64
scripts/build-ios.sh
gh release upload "$tag" build/ios/release/*.ipa build/ios/release/SHA256SUMS-ios.txt --repo "$repo"
gh release upload "$tag" build/ios/release/altstore.json --repo "$repo"
echo "Done: https://github.com/$repo/releases/tag/$tag"
