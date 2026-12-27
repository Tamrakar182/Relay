#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tasks=(:apps:relay:shared:jvmTest :apps:mcp:test checkKotlinAbi)
for m in core messaging rpc streaming services transfer clipboard; do tasks+=(":relay:$m:jvmTest"); done
./gradlew "${tasks[@]}" "$@"
