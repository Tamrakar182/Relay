#!/usr/bin/env bash
# Installs a test APK and runs it on every connected device, in parallel.
#   scripts/test-android.sh <apk> <test package>
# If a test fails, the device's log is kept in build/device-logs.
set -uo pipefail
apk=$1 pkg=$2
adb=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
run() {
  local d=$1 log=$tmp/$1
  for _ in $(seq 60); do [[ $("$adb" -s "$d" shell getprop sys.boot_completed) == 1* ]] && break; sleep 1; done
  echo "== $d, API $("$adb" -s "$d" shell getprop ro.build.version.sdk)" >"$log.out"
  "$adb" -s "$d" install -r -t "$apk" >"$log.install" 2>&1 || { cat "$log.install" >>"$log.out"; return 1; }
  "$adb" -s "$d" logcat -c
  "$adb" -s "$d" shell am instrument -w "$pkg/androidx.test.runner.AndroidJUnitRunner" >>"$log.out" 2>&1
  "$adb" -s "$d" logcat -d | grep -E 'System.out|FATAL|Fatal signal|panic:' | tail -20 >>"$log.out"
  grep -q '^OK (' "$log.out" && return
  mkdir -p build/device-logs && "$adb" -s "$d" logcat -d >"build/device-logs/$d.txt"
  return 1
}
devices=$("$adb" devices | awk '$2=="device"{print $1}'); [[ -n $devices ]] || { echo "no device connected" >&2; exit 2; }
status=0; pids=()
for d in $devices; do run "$d" & pids+=($!); done
for p in "${pids[@]}"; do wait "$p" || status=1; done
cat "$tmp"/*.out; exit $status
