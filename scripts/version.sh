#!/usr/bin/env bash
set -euo pipefail
sed -n 's/^versionName=//p' "$(dirname "$0")/../gradle.properties" | grep .
