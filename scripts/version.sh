#!/usr/bin/env bash
set -euo pipefail
sed -n 's/^ *version = "\(.*\)"$/\1/p' "$(dirname "$0")/../build.gradle.kts" | grep .
