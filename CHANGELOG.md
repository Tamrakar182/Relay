# Changelog

## Unreleased

- Streams can have a priority: `StreamOptions(priority = …)`, and `transfers.send(…, priority = …)`. A higher one always goes first. Relay's own control messages are now `High`; everything else stays `Normal` unless you change it.
- Datagrams: small packets that aren't resent if they get lost, with `relay.onDatagrams(…)` and `relay.datagrams(…)`, or in a service. At most 1,100 bytes. `send` says whether each one was sent. If the other device has an older version, opening fails with the new error `Unsupported`.
- Embedded Tailscale, off unless you ask for it: `direct { tailscale { … } }` joins a Tailscale or Headscale network from inside the app to find your devices. Data still goes over a direct path only.
- Tailscale in the app, under Settings, Other networks. In `relay` and `relay-mcp` it is `--tailscale`, and `relay-mcp login` joins first. Each also takes the address of a Headscale server.
- A device that gets a new address while connected, for example by joining a tailnet, now tells the others within 30 seconds.
- If the Tailscale app already runs on both devices, they find each other through it more reliably: a device keeps its port across restarts, and Tailscale addresses are shared first. There is nothing to log in to.
- Double-clicking the title bar of the Mac app restores its size too, not only expands it.
- Devices on 0.2.0 and 0.3.0 can still connect.
- Recompile code that uses the SDK: some constructors gained a parameter. A `when` over every `RelayError` needs a branch for `Unsupported`.

## 0.3.0

- The app has a new look on Android and Mac: seven color themes, larger type, grouped lists, and buttons that change shape when pressed.
- Settings are regrouped, with brightness and color at the top. You can still pick any color of your own. If you had, it may look slightly different.
- The default color is now Tangerine. On Android 12 and later, the app follows your wallpaper unless you turn off "Match my wallpaper".
- On Android, the status bar icons stay readable when the app's brightness differs from the system's.
- The SDK is the same as in 0.2.0, and the app still works with devices on that version.

## 0.2.0

- Packages, Maven coordinates and app IDs now start with `np.com.manjultamrakar.relay`. Change the imports and the dependency group.
- The SDK is on Maven Central.
- The apps use the new name to recognise each other, so they can't connect to version 0.1.0. Update every device. Android installs the app as a new one: remove the old one and pair again.

## 0.1.0

First version: identity, pairing, permissions, messaging, RPC, streams, versioned services and resumable transfers over direct QUIC connections, found through the local network or Tailcat. Messages can be saved and delivered later. Clipboard sharing. Pairing with devices nearby by comparing digits. On Android, whole folders can be sent and received files saved to shared storage. Includes a command-line tool, an MCP server and an example app for desktop and Android.
