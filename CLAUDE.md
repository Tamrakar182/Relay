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
- `relay/core`, `messaging`, `rpc`, `streaming`, `services`, `transfer`, `clipboard`: the SDK. `relay/testing`: simulated network.
- `samples/desktop`: a separate project that uses the packaged library.
- `apps/mcp`: MCP server, see docs/MCP.md. `apps/cli`: command-line tool. `apps/relay`: example app (`shared`, `desktop`, `android`, `ios`). Public API only.

## Commands

Set `JAVA_HOME` to JDK 21. Rebuild native libraries after changing Go code; Gradle doesn't.

    scripts/build-native.sh macos-arm64
    ./gradlew :relay:core:jvmTest :relay:messaging:jvmTest :relay:rpc:jvmTest :relay:streaming:jvmTest :relay:services:jvmTest :relay:transfer:jvmTest :relay:clipboard:jvmTest :apps:relay:shared:jvmTest :apps:mcp:test :transport:direct:jvmTest
    (cd native/relaynet && go vet ./... && go test -race ./...)

iOS targets exist only with `-Pios`. Build their engine with `scripts/build-native.sh ios-arm64 ios-simulator-arm64`.

    ./gradlew -Pios :transport:direct:iosSimulatorArm64Test :apps:relay:shared:iosSimulatorArm64Test

After changing the public API on purpose, run `./gradlew updateKotlinAbi`.

After changing dependencies, run `scripts/licenses.py`: it writes the list the example app shows and `apps/THIRD_PARTY_LICENSES.txt`.

Workflows are in `.github`; docs/RELEASING.md says how to release. CI runs on Linux; the Mac workflow only starts by hand. Pin actions to a commit.

`java scripts/Icons.java` draws the icon everywhere it is used. Don't edit its output.

docs/TESTING.md covers emulators, phones and the tests that use public relays.
