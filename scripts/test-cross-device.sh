#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "$0")/.."
serial=$1 via=$2; shift 2
extra=() size=60
for a in "$@"; do case $a in --handover) extra=(-e handover 1) ;; *) size=$a ;; esac; done
adb=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
pkg=np.com.manjultamrakar.relay.transport.direct.test
name=phone-$RANDOM
tmp=$(mktemp -d); pid=
cleanup() { [[ -n $pid ]] && kill "$pid" 2>/dev/null && wait "$pid" 2>/dev/null; rm -rf "$tmp"; }
trap cleanup EXIT
flag=(); case $via in any) ;; tailscale) flag=(--lan-only) ;; *) flag=("--$via-only") ;; esac
RELAY_HOME=$tmp/home apps/cli/build/install/relay/bin/relay ${flag[@]+"${flag[@]}"} --trace "$tmp/trace" receive "$tmp/in" --invite >"$tmp/mac" 2>&1 & pid=$!
for _ in $(seq 120); do grep -q '^Receiving' "$tmp/mac" && break; sleep 0.5; done
code=$(grep '^relay://' "$tmp/mac") || { cat "$tmp/mac"; exit 1; }
[[ $via != tailscale ]] || code=$(scripts/tailnet-invitation.py "$code") || exit 1
"$adb" -s "$serial" install -r -t transport/direct/build/outputs/apk/androidTest/direct-androidTest.apk >/dev/null || exit 1
if [[ ${#extra[@]} -gt 0 ]]; then
  for _ in $(seq 30); do "$adb" -s "$serial" shell ip -4 addr show wlan0 | grep -q inet && break; sleep 1; done
  sleep 3
fi
"$adb" -s "$serial" logcat -c
"$adb" -s "$serial" shell am instrument -w -e class np.com.manjultamrakar.relay.direct.CrossDeviceTest \
  -e invite "$code" -e via "$via" -e name "$name" -e megabytes "$size" ${extra[@]+"${extra[@]}"} \
  "$pkg/androidx.test.runner.AndroidJUnitRunner" >"$tmp/phone" 2>&1
sleep 1
echo "== $serial via $via ${extra[*]:-}"
"$adb" -s "$serial" logcat -d | grep -oE 'relay-test: .*|FATAL.*|panic:.*' | uniq
grep -v '^relay://' "$tmp/mac"
ok=0
grep -q '^OK (1 test)' "$tmp/phone" || { ok=1; cat "$tmp/phone"; }
want=$("$adb" -s "$serial" logcat -d | grep -oE 'relay-test: sha256 [0-9a-f]{64}' | tail -1 | cut -d' ' -f3)
got=$(shasum -a 256 "$tmp/in/$name.bin" 2>/dev/null | cut -d' ' -f1)
[[ -n $want && $want == "$got" ]] || { echo "file is missing or different"; ok=1; }
grep -q "hello from $name" "$tmp/mac" || { echo "message is missing"; ok=1; }
[[ $ok == 0 ]] && echo PASS || echo FAIL
exit $ok
