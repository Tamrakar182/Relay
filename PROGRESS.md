# Progress

Updated 2026-12-25. "Verified" means a test or a run on the named system showed it. Everything else is under "Not verified" or "Not built".

## Phase 0 gate: passed, except on a physical phone

| Question | Result | Evidence |
|---|---|---|
| QUIC over an ICE path | Works | `native/relaynet/session` tests |
| Tailcat carries signaling only | A private DERP relay carried 0 bytes during a 100 MiB transfer | `TestPayloadNeverUsesTheRelay` |
| Direct-only is enforced | VPN interfaces, relay candidates and unbound sockets are refused | `route`, `coordination` and `session` tests |
| Go engine from Kotlin | Works on macOS arm64 and Android arm64 emulators | `RelayNetTest` |

## Verified

| What | macOS arm64 | Android emulator, API 29 and 37 |
|---|---|---|
| Pairing, messages, file transfer over the real engine | Yes | Yes |
| mDNS finds a device that moved to another port | Yes | Yes, two instances on one emulator |
| Mac and Android: pairing, message with receipt, 60 MB file, pause and resume | Yes | Yes, over LAN and over public Tailcat relays |
| Wi-Fi lost during a transfer: reconnects over the mobile interface and resumes | Yes | Yes, over LAN and over Tailcat |

File contents were compared by SHA-256 computed separately on each side.

On a simulated network, on the JVM only: permissions, single-use and expiring invitations, simultaneous dials, message order and de-duplication while links flap, expiry, RPC timeouts and cancellation, resume after both apps restart, changed source files, full disk, cancelling from either side, unsafe paths.

On a simulated NAT: hole punching works for port-restricted pairs and for symmetric to open; two symmetric NATs fail closed.

## Not verified

- Any physical phone, a real mobile network, a real NAT. The emulator's "mobile" interface reaches the Mac through the same computer.
- Windows and Linux. The engine compiled for both early on, but has never run there.
- VPN lockdown on Android, and an existing Tailscale network.
- mDNS between two separate machines.
- `AndroidStore`, `Uri.asSource`, files above 4 GB, battery use, background limits.
- Throughput on a real network. On loopback one session reaches about 13 MB/s, about the same as plain quic-go; nothing has been tuned.

## Not built

- Embedded Tailscale (tsnet) and USB coordination
- Streaming API beyond `openStream` and `serve`; the service registry DSL
- Clipboard, example app, inspector, MCP server, samples
- Maven publishing, binary compatibility checks, CI
- Persistent transfer history; the outbox of messages is in memory

## Bugs found by running on real systems

- Android 10 names its mobile interface `radio0`, which the name allowlist refused. Android's own network types now decide.
- Closing a stream right after finishing it lost unacknowledged data.
- Stopping during a trust update crashed the process.
- A file chunk that landed just after a cancel undid the cancel.
- A message handler interrupted by a lost link ran twice.
