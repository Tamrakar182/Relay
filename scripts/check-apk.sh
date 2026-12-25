#!/usr/bin/env bash
# Checks what a library update or a missing key could quietly break in the
# Android app: its permissions, processors, licenses and signature.
#   scripts/check-apk.sh [--signed] <apk>
set -euo pipefail
signed=; [[ $1 == --signed ]] && { signed=1; shift; }
apk=$1
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
tool() { find "$sdk/build-tools" -name "$1" -type f | sort -V | tail -1; }
fail() { echo "::error::$1" >&2; exit 1; }

expected="ACCESS_NETWORK_STATE CAMERA CHANGE_NETWORK_STATE FOREGROUND_SERVICE FOREGROUND_SERVICE_CONNECTED_DEVICE INTERNET POST_NOTIFICATIONS RECEIVE_BOOT_COMPLETED"
badging=$("$(tool aapt2)" dump badging "$apk")
permissions=$(sed -n "s/^uses-permission[^']*'android\.permission\.\([A-Z_]*\)'.*/\1/p" <<< "$badging" | sort -u | xargs)
[[ $permissions == "$expected" ]] || fail "The app's permissions changed: $permissions"

files=$(unzip -Z1 "$apk")
for abi in arm64-v8a x86_64; do
  grep -qx "lib/$abi/librelaynet.so" <<< "$files" || fail "The engine for $abi is missing. Run scripts/build-native.sh."
done
# On a processor without the engine, the app would install and crash.
[[ $(sed -n 's#^lib/\([^/]*\)/.*#\1#p' <<< "$files" | sort -u | xargs) == "arm64-v8a x86_64" ]] || fail "The app claims processors that the engine isn't built for."
grep -q 'files/licenses' <<< "$files" || fail "The license list is missing."

if [[ -n $signed ]]; then
  certs=$("$(tool apksigner)" verify --print-certs "$apk")
  echo "$certs"
  ! grep -q 'CN=Android Debug' <<< "$certs" || fail "Signed with the debug key."
fi
echo "Permissions, processors and licenses are as expected${signed:+, and it is signed with a release key}."
