<div align="center">

<img src="docs/images/icon.png" width="112" alt="">

# Relay

**Send files, text and your clipboard straight between your own devices.**

No account, and no server that ever carries your data.

[![CI](https://github.com/Tamrakar182/Relay/actions/workflows/ci.yml/badge.svg)](https://github.com/Tamrakar182/Relay/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Tamrakar182/Relay?color=D9480F)](https://github.com/Tamrakar182/Relay/releases)
[![Maven Central](https://img.shields.io/maven-central/v/np.com.manjultamrakar.relay/relay-direct?label=Maven%20Central&color=D9480F)](https://central.sonatype.com/artifact/np.com.manjultamrakar.relay/relay-direct)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-D9480F)](LICENSE)

</div>

**Get it for:** [Android](#android) · [iPhone](#iphone-and-ipad) · [macOS](#macos) · [Command line and MCP](#command-line-tool-and-mcp-server) · [Kotlin SDK](#the-sdk)

Relay is a Kotlin Multiplatform SDK for building that into your own app, and an example app for Android,
iPhone and the Mac that uses it.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/mac-send-dark.png">
  <img src="docs/images/mac-send-light.png" alt="The Mac app sending a file to a phone" width="800">
</picture>

<table><tr>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-send-dark.png"><img src="docs/images/android-send-light.png" alt="The Android app connected to a Mac over the local network" width="100%"></picture></td>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-receive-dark.png"><img src="docs/images/android-receive-light.png" alt="The Android app receiving a video from the Mac" width="100%"></picture></td>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-clipboard-dark.png"><img src="docs/images/android-clipboard-light.png" alt="Text and a link sent from the Mac, in the clipboard history" width="100%"></picture></td>
</tr></table>

> [!WARNING]
> **Relay is young.** It works between Macs with Apple silicon and Android, tried on emulators with
Android 10 and 17 and on one Android 16 phone over Wi-Fi. It hasn't been tried on a real mobile
network, and has had no outside security review. [PROGRESS.md](PROGRESS.md) lists what has been
verified and what hasn't.
> The iPhone app is new and has only run in the iOS simulator.

## The app

- Send files, folders and text to devices on the same network, without pairing. The receiver is asked first.
- Works with [LocalSend](https://localsend.org): each sees the other and can send to it.
- Speaks Android's own Quick Share over Wi-Fi, so the other phone needs no extra app. If it doesn't show up,
  scan the code that Relay shows with it.
- Choose the folder that received files are saved in, on Android and the Mac.
- See what you sent and received in History, and search it by file or device.
- Add your own devices as favorites, by scanning a code or comparing six digits. They reach each other
  from other networks too, and can send without asking.
- Between Relay devices, transfers pause, resume, and survive a lost connection or a restart.
- Share the clipboard with favorites. What password managers mark as secret is left out.
- Runs in the background, from the menu bar or a notification. On iPhone it works while it is open.
- Find your devices on other networks over your Tailscale or Headscale network, if you turn it on.

There are also a command-line tool, `relay`, and an [MCP server](docs/MCP.md) that lets an AI
assistant send things to your devices, asking you each time.

## Install

### Android

[![Download the APK](https://img.shields.io/badge/Download-APK-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Tamrakar182/Relay/releases/latest)
[![Get it on Obtainium](https://img.shields.io/badge/Obtainium-Get%20updates-D9480F?style=for-the-badge&logo=obtainium&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Tamrakar182/Relay/)

For 64-bit phones with Android 8 or later. It was tried on Android 10, 16 and 17.

- **APK:** download `relay-<version>.apk` from the [latest release](https://github.com/Tamrakar182/Relay/releases/latest) and open it on the phone.
- **Obtainium:** installs Relay from GitHub and tells you about updates. Install [Obtainium](https://github.com/ImranR98/Obtainium) first, then tap the button on your phone.

### iPhone and iPad

[![Download the IPA](https://img.shields.io/badge/Download-IPA-000000?style=for-the-badge&logo=apple&logoColor=white)](https://github.com/Tamrakar182/Relay/releases/latest)
[![How to install it](https://img.shields.io/badge/How%20to-Install-D9480F?style=for-the-badge)](docs/INSTALL_IOS.md)

For iOS and iPadOS 15 or later. Relay isn't in the App Store, so you sign and install it with your own Apple Account.

- **AltStore or SideStore:** add this source, which also brings updates:
  ```
  https://github.com/Tamrakar182/Relay/releases/latest/download/altstore.json
  ```
- **Sideloadly:** download `relay-<version>.ipa` from the [latest release](https://github.com/Tamrakar182/Relay/releases/latest) and install it from a computer.

With a free Apple Account, the app has to be renewed every 7 days. [The guide](docs/INSTALL_IOS.md) explains how, and what works differently on iPhone.

### macOS

[![Install with Homebrew](https://img.shields.io/badge/Homebrew-relay--app-FBB040?style=for-the-badge&logo=homebrew&logoColor=white)](https://github.com/Tamrakar182/homebrew-tap)
[![Download the .dmg](https://img.shields.io/badge/Download-.dmg-000000?style=for-the-badge&logo=apple&logoColor=white)](https://github.com/Tamrakar182/Relay/releases/latest)

For Macs with Apple silicon and macOS 13 or later. With [Homebrew](https://brew.sh):

```sh
brew install --cask tamrakar182/tap/relay-app
```

Or download `relay-<version>-mac-arm64.dmg` from the [latest release](https://github.com/Tamrakar182/Relay/releases/latest), open it and drag Relay to Applications.

Apple hasn't checked the app, so the first time, macOS blocks it: allow it under **System Settings > Privacy & Security > Open Anyway**.

### Command-line tool and MCP server

[![Install with Homebrew](https://img.shields.io/badge/Homebrew-relay--cli%20%C2%B7%20relay--mcp-FBB040?style=for-the-badge&logo=homebrew&logoColor=white)](https://github.com/Tamrakar182/homebrew-tap)

Also for Macs with Apple silicon. Homebrew installs the Java they need:

```sh
brew install tamrakar182/tap/relay-cli
brew install tamrakar182/tap/relay-mcp
```

`relay help` lists the commands, and [the MCP guide](docs/MCP.md) shows how to connect an assistant. Without Homebrew, take the `.zip` files from the [latest release](https://github.com/Tamrakar182/Relay/releases/latest) and install Java 21 yourself.

### Other devices

There is no app for Windows or Linux. They can exchange files with Relay through [LocalSend](https://localsend.org) on the same network. So far that was only tried with LocalSend's command-line tool.

A copy you [build yourself](#build) has another signature: uninstall it before installing a released Android app, and the other way around.

## The SDK

```kotlin
val relay = Relay.create {
    namespace = "com.example.app"
    store = FileStore(File(home, ".example"))            // AndroidStore(context) on Android
    defaultPermissions = setOf(Messaging.SEND, Transfers.SEND)
    direct { lan(); tailcat() }                          // direct(context) { … } on Android
}
relay.start()

// Pair: show the invitation on one device, accept it on the other.
val code = relay.pairing.createInvite().code
val mac = relay.pairing.accept(codeFromTheOtherDevice).device

// Messages
relay.messaging.on<BuildCompleted>("build.completed") { println(it.payload) }
relay.send(mac, "build.completed", BuildCompleted("Collector", 12_000))

// Or save it, and let it arrive whenever the device is next reachable
relay.messaging.enqueue(mac, "build.completed", BuildCompleted("Collector", 12_000))

// Calls
relay.handle<Unit, String>("status") { "ok" }
val status: String = relay.request(mac, "status")

// Streams, in both directions, slowed to the receiver's pace
relay.onStream<Unit, NetworkEvent>("network.events") { events.collect { send(it) } }
relay.stream<NetworkEvent, Unit, _>(mac, "network.events") { incoming.collect(::show) }

// Or group them into a versioned service that other devices can discover
relay.registerService("com.example.builds", version = 2) {
    event<BuildCompleted>("completed") { println(it.payload) }
    request<Unit, String>("status") { "ok" }
}
val builds = relay.service(mac, "com.example.builds", versions = setOf(1, 2))

// Clipboard, on both devices
relay.clipboard.sync(DesktopClipboard())             // AndroidClipboard(context) on Android

// Files: pause, resume, and continue after a lost connection or a restart
relay.transfers.receiveInto(FolderDestination(downloads)) { offer -> askUser(offer) }
val transfer = relay.transfers.send(mac, File("video.mp4").asSources())
```

It is on Maven Central:

```kotlin
repositories { google(); mavenCentral() }
dependencies { implementation("np.com.manjultamrakar.relay:relay-direct:0.2.0") }
```

The other modules are `relay-messaging`, `relay-rpc`, `relay-streaming`, `relay-services`,
`relay-clipboard` and `relay-transfer`, with `relay-testing` for a simulated network in
tests. [samples/desktop](samples/desktop) is a small complete project.

## Direct or not at all

Relay sends application data only over a direct path between the two devices, on a physical network
interface. If there is none, connecting fails with `DirectPathUnavailable`. It never falls back to a
relay. Some networks, such as two symmetric NATs, can't be crossed this way.

`tailcat()` uses Tailscale's public relays to exchange connection setup (keys, addresses), never
data. Leave it out to stay on networks you can already reach.

## Build

Needs JDK 21, Go 1.27.5 or newer, and for Android the SDK with NDK 28.2. The Mac library needs an
Apple silicon Mac, and the iPhone app also Xcode.

```sh
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64

./gradlew :apps:relay:desktop:run             # Mac app
./gradlew :apps:relay:android:installDebug    # Android app
./gradlew :apps:cli:installDist               # then apps/cli/build/install/relay/bin/relay help
```

For the iPhone app in the simulator, open `apps/relay/ios/Relay.xcodeproj` in Xcode after running
`scripts/build-native.sh ios-simulator-arm64`. `scripts/build-native.sh ios-arm64 && scripts/build-ios.sh` makes the `.ipa`.

## Documentation

[Architecture](docs/ARCHITECTURE.md) · [Security](docs/SECURITY.md) · [Networking](docs/NETWORKING.md) · [Protocol v1](docs/PROTOCOL_V1.md) · [Testing](docs/TESTING.md) · [Decisions](docs/DECISIONS.md) · [Releasing](docs/RELEASING.md)

Questions, bugs and connection reports from your own network are welcome:
see [CONTRIBUTING.md](CONTRIBUTING.md). Report security
problems [privately](docs/SECURITY.md#reporting-a-problem).

Licensed under [Apache 2.0](LICENSE). Relay isn't affiliated with Tailscale.
