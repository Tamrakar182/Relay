#!/usr/bin/env bash
# Runs the tests that use the simulated network, and checks the public API. They
# need no native library, so any system will do.
set -euo pipefail
cd "$(dirname "$0")/.."
tasks=(:apps:relay:shared:jvmTest :apps:mcp:test checkKotlinAbi)
for m in core messaging rpc streaming services transfer clipboard; do tasks+=(":relay:$m:jvmTest"); done
./gradlew "${tasks[@]}" "$@"
