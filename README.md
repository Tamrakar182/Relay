# Relay

A Kotlin Multiplatform SDK that connects a person's own devices directly: typed messages, calls and resumable file transfers, without an account and without any server that carries the data.

**Status: 0.1.0, in development.** It works between macOS (Apple silicon) and Android emulators. It has not been tried on a physical phone or a real mobile network. [PROGRESS.md](PROGRESS.md) lists what has been verified and what hasn't.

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

// Calls
relay.handle<Unit, String>("status") { "ok" }
val status: String = relay.request(mac, "status")

// Files: pause, resume, and continue after a lost connection or a restart
relay.transfers.receiveInto(FolderDestination(downloads)) { offer -> askUser(offer) }
val transfer = relay.transfers.send(mac, File("video.mp4").asSources())
```

## Direct or not at all

Relay sends application data only over a direct path between the two devices, on a physical network interface. If there is none, connecting fails with `DirectPathUnavailable`. It never falls back to a relay. Some networks, such as two symmetric NATs, can't be crossed this way.

`tailcat()` uses Tailscale's public relays to exchange connection setup (keys, addresses), never data. Leave it out to stay on networks you can already reach.

## Build

Needs JDK 21, Go 1.27, and the Android SDK with NDK 28.2 for Android.

```sh
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64
./gradlew :apps:cli:installDist
apps/cli/build/install/relay/bin/relay help
```

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Security](docs/SECURITY.md)
- [Networking](docs/NETWORKING.md)
- [Protocol v1](docs/PROTOCOL_V1.md)
- [Testing](docs/TESTING.md)
- [Decisions](docs/DECISIONS.md)

Licensed under [Apache 2.0](LICENSE).
