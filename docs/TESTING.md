# Testing

| Command                                                                                                                      | Covers                                                                                                                                                                                     |
|------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `./gradlew jvmTest`                                                                                                          | The SDK on a simulated network, and end to end over the real engine on this computer                                                                                                       |
| `cd native/relaynet && go test -race ./...`                                                                                  | The engine, simulated NATs, and proof that a relay carries no data. Add `-tags "$(../../scripts/tailscale-tags.sh)"` to test what the native library is built from                         |
| `scripts/test-tailscale.sh [emulator serial]`                                                                                | Embedded Tailscale against a fake control server on this computer. No account needed                                                                                                       |
| `scripts/test-android.sh <apk> <test package>`                                                                               | A test APK on every connected device                                                                                                                                                       |
| `scripts/test-cross-device.sh <serial> <lan\|tailscale\|tailcat\|any> [--handover] [MB]`                                     | One Android device against this computer                                                                                                                                                   |
| `RELAY_APP_DEVICE=<serial> ./gradlew :apps:relay:desktop:test`                                                               | The Android app through its own screens. Install it and clear its data first. Add `RELAY_APP_CAMERA=<png>` for an emulator started with `-camera-back imagefile:<png>` to pair by scanning |
| `RELAY_WINDOW_TEST=1 ./gradlew :apps:relay:desktop:test`                                                                     | The Mac app's real window for a few seconds: dropped files, closing to the menu bar                                                                                                        |
| `./gradlew -Pios :transport:direct:iosSimulatorArm64Test :apps:relay:shared:iosSimulatorArm64Test` | The SDK over the real engine, LocalSend and Quick Share in the iOS simulator. Needs Xcode and `scripts/build-native.sh ios-simulator-arm64` |
| `RELAY_SCREENSHOTS=$PWD/docs/images RELAY_APP_DEVICE=<serial> ./gradlew :apps:relay:desktop:test --tests '*ScreenshotTest*'` | Retakes the README's pictures with an emulator and the Mac app's screens. Install the app and clear its data first                                                                         |
| `RELAY_BENCH=1 ./gradlew :transport:direct:jvmTest --tests '*ThroughputTest*'`                                               | Speed of real files through the whole SDK on this computer                                                                                                                                 |
| `scripts/test-vpn.sh <emulator serial>`                                                                                      | The Android app beside a VPN like Tailscale's. Build `:transport:direct:assembleAndroidDeviceTest :apps:relay:android:assembleDebug` first                                                 |

`RELAY_LOCALSEND_CLI=<path>` makes `LocalSendTest` exchange files with the real LocalSend command-line
tool, from [its releases](https://github.com/localsend/localsend/releases). It uses real multicast.

`RELAY_QUICKSHARE=1 RELAY_APP_DEVICE=<serial> ./gradlew :apps:relay:desktop:test --tests '*QuickSharePhoneTest*'`
exchanges a 5 MB file with the Quick Share of a real phone on the same Wi-Fi. It opens Quick Share on the
phone's screen and taps there, and removes its file afterwards. An emulator's network can't pass the discovery.

`SaveFolderOnDeviceTest`, part of the same tests as `AppOnDeviceTest`, chooses a folder with Android's own picker and
receives into it. Clear the app's data before each of the two.

`:apps:relay:shared:connectedAndroidDeviceTest` runs Quick Share on an emulator or phone, against itself. On Android 17,
install the test with `adb install -g`, or it isn't allowed on the local network.

`:apps:relay:shared:jvmTest` draws every screen to `apps/relay/shared/build/screens`.

`./gradlew checkKotlinAbi` fails if the public API changed. If that was intended, run
`updateKotlinAbi` and look at the difference in `api/`.

To try the packaged library, run `./gradlew publishAllPublicationsToLocalRepository`, then
`./gradlew -p samples/desktop installDist`. `samples/desktop/src/main/kotlin/Main.kt` says how to
use it.

Rebuild native libraries first if Go code changed.

`RELAY_LIVE_TESTS=1` adds tests that use Tailscale's public relays. `test-cross-device.sh` uses them
too unless given `lan`. They send connection setup only.

`--handover` turns the device's Wi-Fi off during the transfer and on again afterwards. On a phone it
then uses mobile data.

Applications can test with `relay-testing`: `SimulatedNetwork` adds latency, limits bandwidth, and
drops or pauses links.
