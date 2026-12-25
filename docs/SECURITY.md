# Security

## What Relay protects

- **Identity.** Each installation has an Ed25519 key. The device ID is the SHA-256 of its public key, so an ID can't be claimed without the key.
- **Data in transit.** TLS 1.3 inside QUIC. Certificates are self-signed; both sides instead check that the peer's key matches the expected device ID, which replaces the usual authority check.
- **Direct path only.** Relay and TURN candidates are rejected. Sockets are bound to physical interfaces, and the chosen path is checked before any data is sent. Being on a VPN interface counts as not direct, because a VPN may relay.
- **Pairing.** An invitation holds a 128-bit secret, works once and expires (5 minutes by default). Both sides show the same six digits.
- **Permissions.** Each paired device holds a set of permissions here. New devices get none unless the application sets defaults. Only registered services and methods can be reached.
- **Received files.** Paths are made relative and safe, existing files are never replaced, links aren't followed out of the folder, and every chunk is checked.

On Android, interfaces are approved by the system's own network type rather than by name. A VPN with lockdown makes the connection fail, and Relay doesn't try to get around it.

## What it doesn't protect against

- Someone who gets an invitation before it's used. Send it privately, compare the digits, and use `approvePairing`.
- A paired device that turns hostile, within the permissions it holds.
- Malware or another user who can read the application's files. On desktop, the key is a file only its owner can read. On Android it's encrypted with a key held in the Keystore.
- Observers learning that two devices communicate. Peers see each other's IP addresses. With Tailcat, its relays see both devices' addresses and when they connect. With discovery on, the device ID is visible on the local network.

## Diagnostics

Traces hold durations, sizes, method names, shortened device IDs and error names. They leave out names, addresses, secrets and contents, and stay on the device. Tests check exports for leaks.

Relay has had no outside security review.
