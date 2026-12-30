<div align="center">

<img src="docs/images/icon.png" width="112" alt="">

# Relay

**Send files, text and your clipboard straight between your own devices.**

No account, and no server that ever carries your data.

[![CI](https://github.com/Tamrakar182/Relay/actions/workflows/ci.yml/badge.svg)](https://github.com/Tamrakar182/Relay/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-D9480F)](LICENSE)

</div>

Relay is a Kotlin Multiplatform SDK for building that into your own app, and an example app for Mac
and Android that uses it.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/mac-transfers-dark.png">
  <img src="docs/images/mac-transfers-light.png" alt="The Mac app sending a video to a phone, with a progress bar, speed and time left" width="800">
</picture>

<table><tr>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-devices-dark.png"><img src="docs/images/android-devices-light.png" alt="The Android app connected to a Mac over the local network" width="100%"></picture></td>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-transfers-dark.png"><img src="docs/images/android-transfers-light.png" alt="The Android app receiving a video from the Mac" width="100%"></picture></td>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-clipboard-dark.png"><img src="docs/images/android-clipboard-light.png" alt="Text and a link sent from the Mac, in the clipboard history" width="100%"></picture></td>
<td><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/android-shelf-dark.png"><img src="docs/images/android-shelf-light.png" alt="Files and text on the Mac&#39;s shelf, ready to fetch" width="100%"></picture></td>
</tr></table>

> [!WARNING]
> **Relay is young.** It works between Macs with Apple silicon and Android, tried on emulators with
Android 10 and 17 and on one Android 16 phone over Wi-Fi. It hasn't been tried on a real mobile
network, and has had no outside security review. [PROGRESS.md](PROGRESS.md) lists what has been
verified and what hasn't.

## The app

- Send files, folders and text to devices on the same network, without pairing. The receiver is asked first.
- Works with [LocalSend](https://localsend.org): each sees the other and can send to it.
- Add your own devices as favorites, by scanning a code or comparing six digits. They reach each other
  from other networks too, and can send without asking.
- Between Relay devices, transfers pause, resume, and survive a lost connection or a restart.
- Share the clipboard with favorites. What password managers mark as secret is left out.
- Put things on the shelf for your favorites to fetch when they want.
- Runs in the background, from the menu bar or a notification.
- Find your devices on other networks over your Tailscale or Headscale network, if you turn it on.

There are also a command-line tool, `relay`, and an [MCP server](docs/MCP.md) that lets an AI
assistant send things to your devices, asking you each time.

## Install

- **Android:** download `relay-<version>.apk`
  from [Releases](https://github.com/Tamrakar182/Relay/releases) and open it on the phone. It needs
  Android 8 or later, and was tried on 10, 16 and 17.
- **Mac with Apple silicon:** download `relay-<version>-mac-arm64.dmg`, open it and drag Relay to
  Applications. Or, with [Homebrew](https://brew.sh):
  `brew install --cask tamrakar182/tap/relay-app`. It isn't notarized by Apple, so macOS refuses to
  open it at first: go to System Settings, Privacy & Security, and choose Open Anyway.
- **Command-line tool and MCP server,** on a Mac with Apple silicon:

  ```sh
  brew install tamrakar182/tap/relay-cli
  brew install tamrakar182/tap/relay-mcp
  ```

A copy you build yourself has another signature: uninstall it before installing one from Releases,
and the other way around. There is no iPhone app.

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
Apple silicon Mac.

```sh
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64

./gradlew :apps:relay:desktop:run             # Mac app
./gradlew :apps:relay:android:installDebug    # Android app
./gradlew :apps:cli:installDist               # then apps/cli/build/install/relay/bin/relay help
```

## Documentation

[Architecture](docs/ARCHITECTURE.md) · [Security](docs/SECURITY.md) · [Networking](docs/NETWORKING.md) · [Protocol v1](docs/PROTOCOL_V1.md) · [Testing](docs/TESTING.md) · [Decisions](docs/DECISIONS.md) · [Releasing](docs/RELEASING.md)

Questions, bugs and connection reports from your own network are welcome:
see [CONTRIBUTING.md](CONTRIBUTING.md). Report security
problems [privately](docs/SECURITY.md#reporting-a-problem).

Licensed under [Apache 2.0](LICENSE). Relay isn't affiliated with Tailscale.
