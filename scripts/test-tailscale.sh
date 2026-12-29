#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
serial=${1:-}
pkg=np.com.manjultamrakar.relay.transport.direct.test
host=127.0.0.1
[[ -z $serial ]] || host=10.0.2.2
tmp=$(mktemp -d)
file=$tmp/url
(cd native/relaynet && RELAY_FAKE_CONTROL_FILE=$file RELAY_FAKE_CONTROL_HOST=$host go test -count=1 -timeout 30m -run TestServeControlForOtherTests ./coordination/tailscalelink >"$tmp/log" 2>&1) &
server=$!
trap 'rm -f "$file"; wait $server || true; rm -rf "$tmp"' EXIT
until [[ -s $file ]]; do
  kill -0 $server 2>/dev/null || { cat "$tmp/log" >&2; exit 1; }
  sleep 0.2
done
url=$(cat "$file")
if [[ -z $serial ]]; then
  RELAY_TAILSCALE_CONTROL=$url ./gradlew :transport:direct:jvmTest --tests '*TailscaleTest*'
  exit
fi
adb=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
./gradlew -q :transport:direct:assembleAndroidDeviceTest
"$adb" -s "$serial" install -r -t "$(find transport/direct/build/outputs/apk -name '*.apk' | head -1)" >/dev/null
"$adb" -s "$serial" shell am instrument -w -e class np.com.manjultamrakar.relay.direct.TailscaleTest \
  -e tailscale "${url/127.0.0.1/$host}" "$pkg/androidx.test.runner.AndroidJUnitRunner" | tee "$tmp/result"
grep -q '^OK (' "$tmp/result"
