#!/usr/bin/env bash
# Uses the example app on an emulator beside a VPN that apps may not bypass, as
# with Tailscale's app. This computer is the other device.
#   scripts/test-vpn.sh <emulator serial>
# Needs both APKs: ./gradlew :transport:direct:assembleAndroidDeviceTest :apps:relay:android:assembleDebug
set -euo pipefail
cd "$(dirname "$0")/.."
serial=$1 vpn=com.tamrakar.relay.transport.direct.test app=com.tamrakar.relay.app
[[ $serial == emulator-* ]] || { echo "only for emulators: it would end a VPN in use" >&2; exit 2; }
a() { "${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb" -s "$serial" "$@"; }
a install -r -t "$(find transport/direct/build/outputs -name '*.apk' | head -1)" >/dev/null
a install -r "$(find apps/relay/android/build/outputs/apk/debug -name '*.apk')" >/dev/null
a shell pm clear $app >/dev/null
uid=$(a shell dumpsys package $app | grep -oE '(appId|userId)=[0-9]+' | head -1 | cut -d= -f2)
vpn() { a shell am start -n $vpn/com.tamrakar.relay.direct.TestVpnActivity ${1:+--es routes "$1"} >/dev/null; }
up() {
  vpn "$1"
  for _ in $(seq 40); do a shell ip route get 100.64.0.9 uid "$uid" 2>/dev/null | grep -q 'dev tun' && return; sleep 0.25; done
  echo "the VPN didn't start" >&2; exit 1
}
a shell appops set $vpn ACTIVATE_VPN allow
trap 'vpn ""' EXIT

up 0.0.0.0/0
# The source must be the VPN's address: Relay refuses such addresses.
a shell ip route get 192.0.2.1 uid "$uid" | grep -q 'src 100.101.102.103' && echo "Seen when a VPN carries everything"

up 100.64.0.0/10,fd7a:115c:a1e0::/48
RELAY_APP_DEVICE=$serial ./gradlew :apps:relay:desktop:test --rerun -q
grep -ho 'paired:.*' apps/relay/desktop/build/test-results/test/*.xml
a shell ip route get 100.64.0.9 uid "$uid" | grep -q 'dev tun' && echo "PASS: connected beside a VPN like Tailscale's"
