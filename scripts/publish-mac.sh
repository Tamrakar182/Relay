#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
repo=Tamrakar182/Relay
version=$(scripts/version.sh)
tag=v$version
fail() { echo "$1" >&2; exit 1; }

[[ $(uname -sm) == "Darwin arm64" ]] || fail "This needs a Mac with Apple silicon."
[[ -z $(git status --porcelain) ]] || fail "There are uncommitted changes, which $tag doesn't have."
published=$(gh api "repos/$repo/commits/$tag" --jq .sha) || fail "Can't find $tag on GitHub. Push the tag first."
[[ $(git rev-parse HEAD) == "$published" ]] || fail "This isn't the code of $tag. Run: git switch --detach $tag"
files=$(gh release view "$tag" --repo "$repo" --json assets --jq '.assets[].name') || fail "There is no release $tag yet. Wait for the Release workflow."
! grep -q '\.dmg$' <<< "$files" || fail "Release $tag already has its Mac files. If only Homebrew is behind, run scripts/update-tap.sh"

JAVA_HOME=$(scripts/mac-jdk.sh); export JAVA_HOME
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64
./gradlew jvmTest checkKotlinAbi :apps:cli:build :apps:mcp:build :apps:relay:desktop:test
scripts/build-mac.sh
gh release upload "$tag" build/release/* --repo "$repo"
scripts/update-tap.sh
echo "Done: https://github.com/$repo/releases/tag/$tag"
