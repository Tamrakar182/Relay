#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tap=Tamrakar182/homebrew-tap
version=$(scripts/version.sh)
scripts/homebrew.sh
[[ -z ${TAP_TOKEN:-} ]] || export GH_TOKEN=$TAP_TOKEN
cd build/homebrew
for file in */*.rb; do
  url=repos/$tap/contents/$file
  old=$(gh api "$url" --jq .sha 2>/dev/null) || old=
  if [[ $old == "$(git hash-object "$file")" ]]; then
    echo "$file is up to date"
    continue
  fi
  gh api --method PUT "$url" --silent -f message="$(basename "$file" .rb) $version" \
    -f content="$(base64 < "$file" | tr -d '\n')" ${old:+-f sha="$old"}
  echo "$file now has $version"
done
