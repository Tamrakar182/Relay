# Security

## Reporting a problem

Use **Report a vulnerability** on the repository's Security tab, not a public issue. Leave out pairing codes and keys. Only the newest version gets fixes.

## What Relay protects

- **Identity.** Each installation has an Ed25519 key. The device ID is the SHA-256 of its public key, so an ID can't be claimed without the key.
- **Data in transit.** TLS 1.3 inside QUIC. Certificates are self-signed; both sides instead check that the peer's key matches the expected device ID, which replaces the usual authority check.
- **Direct path only.** Relay and TURN candidates are rejected. Sockets are bound to physical interfaces, or where Android forbids that, checked against the system's route for each address. A route that changes to a VPN is noticed within 250 ms. The chosen path is checked before any data is sent. Being on a VPN interface counts as not direct, because a VPN may relay.
- **Datagrams.** They travel in the same encrypted session, and the permission is checked again for each one that arrives.
- **Embedded Tailscale.** Off unless the application turns it on. It carries connection setup only, and other devices on the tailnet are refused unless they're paired. Its key is kept in Relay's store, like the device's own. The control server's operator sees the device's name, its addresses and when it's online.
- **Pairing.** An invitation holds a 128-bit secret, works once and expires (5 minutes by default). Both sides show the same six digits.
- **Pairing with a device nearby.** Here only the digits stand between you and someone pretending to be your device, so both people have to confirm them. Each attempt has a one in a million chance of matching by luck; a commitment keeps anyone from trying out values until they match. A device answers such requests, and tells its name, only while the application makes it visible. The example app is visible while it runs, unless that is turned off; then only while its pairing screen is open, for at most 10 minutes.
- **Permissions.** Each paired device holds a set of permissions here. New devices get none unless the application sets defaults. Only registered services and methods can be reached.
- **Guests.** With `guestPermissions` set, devices that aren't paired may use those services while this device is visible, over the local network only. By default there are none. The connection is encrypted, but a guest's name is only what it claims.
- **Received files.** Paths are made relative and safe, existing files are never replaced, links aren't followed out of the folder, and every chunk is checked.

- **Devices nearby in the example app.** While it is visible, everyone on the network sees this device's name and may ask to send files or text. It asks before saving anything, unless "Everyone" is chosen under "Save files without asking". Each device can have one question open, and at most four are open at once.
- **LocalSend devices in the example app.** These transfers use LocalSend's protocol, not Relay's: HTTPS with self-signed certificates, on the same subnet only. The certificate is checked against the fingerprint the device announced, but the announcement itself isn't protected, so someone on the network can pose as a LocalSend device. A switch turns this off.
- **Quick Share.** These transfers use Google's protocol, not Relay's: encrypted, on the same subnet only, but with nothing that proves who is at the other end. Both devices show the same four digits; compare them if it matters. Text is shown without asking first, files are asked about. While on, everyone on the network sees this device's name. A switch turns this off.
- **Example app.** It keeps details of the last 200 transfers (device, times, file names and sizes, and where they were saved) in its private storage until "Clear list" in History. On Android 10 and later, received files go to shared folders, where other apps with access to media or files can read them. The same goes for a folder you choose for them. If that folder is gone or can't be written to, files go to the usual place and the app says so.
- **Saved messages.** `enqueue` keeps a message in Relay's store until it's delivered, cancelled or expired. On Android that's encrypted; on desktop it's a file only its owner can read.
- **Clipboard.** Entries that password managers mark as secret are never recorded or sent automatically. Where Relay can't see that marker (Windows, Linux), it captures nothing by itself. Secrets that aren't marked can't be recognised. History stays in memory, except pinned entries.

On Android, interfaces are approved by the system's own network type rather than by name. If a VPN carries the traffic, the connection fails, and Relay doesn't try to get around it.

## What it doesn't protect against

- Someone who gets an invitation before it's used. Send it privately, compare the digits, and use `approvePairing`.
- A paired device that turns hostile, within the permissions it holds.
- Malware or another user who can read the application's files. On desktop, the key is a file only its owner can read. On Android it's encrypted with a key held in the Keystore.
- Observers learning that two devices communicate. Peers see each other's IP addresses. With Tailcat, its relays see both devices' addresses and when they connect. With discovery on, the device ID is visible on the local network, and in the example app so is the device's name.

## Diagnostics

Traces hold durations, sizes, packet counts, method names, shortened device IDs and error names. They leave out names, addresses, secrets and contents, and stay on the device. Tests check exports for leaks.

Relay has had no outside security review.
