#!/usr/bin/env bash
# Prints the home of a JDK 21 that can package a Mac app. Homebrew's can't: an
# app made with it only runs where Homebrew's libraries are installed.
set -euo pipefail
{
  echo "${JAVA_HOME:-}"
  /usr/libexec/java_home -V 2>&1 | sed -n 's#.* \(/.*\)$#\1#p'
  # Those that Gradle has downloaded.
  find "$HOME/.gradle/jdks" -maxdepth 5 -path '*/Contents/Home' -type d 2>/dev/null || true
} | while read -r home; do
  [[ -x $home/bin/jpackage ]] || continue
  grep -q '^JAVA_VERSION="21[."]' "$home/release" || continue
  ! grep -q '^IMPLEMENTOR="\(Homebrew\|JetBrains\)' "$home/release" || continue
  echo "$home"
done | sed -n 1p | grep . || { echo "No suitable JDK 21. Install one: brew install --cask temurin@21" >&2; exit 1; }
