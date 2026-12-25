# Contributing

Bug reports from real networks and devices help the most: Relay has been tried on few of them. Please attach the app's connection report (the device's menu, **Connection details**, **Copy report**). It holds no names, addresses or contents.

For a larger change, open an issue first. Two things won't change:

- Application data never goes through a server. If there is no direct path, connecting fails.
- Secrets, addresses, file names and contents are never logged or traced.

## Setting up

You need JDK 21, Go 1.27.5 or newer, and for Android the SDK with NDK 28.2. Building the Mac library needs an Apple silicon Mac.

```sh
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64
./gradlew jvmTest checkKotlinAbi :apps:cli:build :apps:mcp:test :apps:relay:desktop:test
(cd native/relaynet && go vet ./... && go test -race ./...)
```

Without a Mac, `scripts/test-simulated.sh` runs everything that needs no native library. CI runs on Linux too, so say in the pull request if a change needs testing on a Mac.

Gradle doesn't rebuild the native libraries: run the script again after changing Go code. [docs/TESTING.md](docs/TESTING.md) covers emulators and phones.

## Before a pull request

- Changed the public API on purpose? Run `./gradlew updateKotlinAbi` and look at the difference.
- Changed dependencies? Run `scripts/licenses.py`.
- Leave `tailscale.com` in `go.mod` at the version Tailcat expects. Others can crash it.
- Say which systems and devices you tested on. [PROGRESS.md](PROGRESS.md) lists only what was seen working.

[Architecture](docs/ARCHITECTURE.md) and [Decisions](docs/DECISIONS.md) explain how the parts fit and why.

Contributions are licensed under [Apache 2.0](LICENSE).
