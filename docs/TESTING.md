# Testing

| Command | Covers |
|---|---|
| `./gradlew jvmTest` | The SDK on a simulated network, and end to end over the real engine on this computer |
| `cd native/relaynet && go test -race ./...` | The engine, simulated NATs, and proof that a relay carries no data |
| `scripts/test-android.sh <apk> <test package>` | A test APK on every connected device |
| `scripts/test-cross-device.sh <serial> <lan\|tailcat\|any> [--handover] [MB]` | One Android device against this computer |

Rebuild native libraries first if Go code changed.

`RELAY_LIVE_TESTS=1` adds tests that use Tailscale's public relays. `test-cross-device.sh` uses them too unless given `lan`. They send connection setup only.

`--handover` turns the device's Wi-Fi off during the transfer and on again afterwards. On a phone it then uses mobile data.

Applications can test with `relay-testing`: `SimulatedNetwork` adds latency, limits bandwidth, and drops or pauses links.
