#!/usr/bin/env bash
# Prints the version in build.gradle.kts.
set -euo pipefail
sed -n 's/^ *version = "\(.*\)"$/\1/p' "$(dirname "$0")/../build.gradle.kts" | grep .
