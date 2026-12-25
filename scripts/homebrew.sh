#!/usr/bin/env bash
# Writes the Homebrew files for a published release into build/homebrew, laid
# out like the tap. It takes the checksums from GitHub and publishes nothing.
#   scripts/homebrew.sh
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(scripts/version.sh)
sums=$(gh release view "v$version" --repo Tamrakar182/Relay --json assets --jq '.assets[] | .name + " " + (.digest | ltrimstr("sha256:"))')
fill() { # <template> <release file> <folder>
  local sum
  sum=$(awk -v f="$2" '$1 == f { print $2 }' <<< "$sums")
  [[ $sum =~ ^[0-9a-f]{64}$ ]] || { echo "Release v$version has no $2." >&2; exit 1; }
  mkdir -p "build/homebrew/$3"
  sed -e 1d -e "s|@VERSION@|$version|g" -e "s|@SHA256@|$sum|" "packaging/$1" > "build/homebrew/$3/$1"
}
rm -rf build/homebrew
fill relay-cli.rb "relay-cli-$version-mac-arm64.zip" Formula
fill relay-mcp.rb "relay-mcp-$version-mac-arm64.zip" Formula
fill relay-app.rb "relay-$version-mac-arm64.dmg" Casks
echo "Copy build/homebrew into the tap, https://github.com/Tamrakar182/homebrew-tap"
