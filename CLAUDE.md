# Relay

Kotlin Multiplatform SDK for direct device-to-device communication, with a Go engine. Read PROGRESS.md for status and docs/DECISIONS.md before changing the design.

## Rules

- Application data never goes over DERP, TURN or any relay. No fallback: fail with `DirectPathUnavailable`.
- Never log or trace secrets, ICE credentials, Tailcat addresses, file names, or message and file contents. Attributes in `diagnostics.span` are exported.
- Say in PROGRESS.md what was verified and where. Don't list untested platforms as working.
- Don't commit, push or publish unless asked.
- `tailscale.com` in go.mod is pinned to the version Tailcat expects. Tailcat uses its internals and can panic with others.

## Layout

- `native/relaynet`: Go engine. `route` owns sockets and interfaces, `coordination` signaling, `icepath` + `quicpath` + `session` the connection, `bindings` the C and JNI interface.
- `transport/relaynet`: Kotlin wrapper over the engine. `transport/direct`: connects it to the SDK.
- `relay/core`, `messaging`, `rpc`, `transfer`: the SDK. `relay/testing`: simulated network.
- `apps/cli`: command-line tool, public API only.

## Commands

Set `JAVA_HOME` to JDK 21. Rebuild native libraries after changing Go code; Gradle doesn't.

    scripts/build-native.sh macos-arm64
    ./gradlew :relay:core:jvmTest :relay:messaging:jvmTest :relay:rpc:jvmTest :relay:transfer:jvmTest :transport:direct:jvmTest
    (cd native/relaynet && go vet ./... && go test -race ./...)

docs/TESTING.md covers emulators, phones and the tests that use public relays.
