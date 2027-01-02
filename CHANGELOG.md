# Changelog

## 0.5.2

The app:

- An app for iPhone and iPad with iOS 15 or later, installed with AltStore, SideStore or Sideloadly. It pairs with Relay on Android and the Mac, and works with LocalSend and Quick Share. It receives only while it is open.

The SDK:

- In `relay-relaynet`, `NativeStream.read` and `write` and `receiveDatagram` take a `NativeBuffer`. Extensions named `read` and `write` still take a `ByteBuffer`. Recompile code that uses them. The other modules are unchanged.

## 0.5.1

The app:

- Choose the folder that received files are saved in, on Android and the Mac: "Save files in" on the Receive screen. If that folder is gone, files go to the usual place and the app says so.
- The camera no longer starts for a moment when pairing from a link ends.

## 0.5.0

The app:

- The Mac and Android apps send to and receive from Android's own Quick Share, on the same network, so the other phone doesn't need Relay. If a phone doesn't show up, choose "Quick Share code" and scan it with the phone. You can turn this off in Settings.
- A calmer, simpler look: plain surfaces in grouped sections, with color kept for the main action, connected devices and progress.
- Each device has its own Send button, and shows its own progress, pause, cancel and "Try again" in the same place.
- Remove single files before sending, or add more to what you chose.
- On the Mac, what you send and who gets it are side by side.
- Removing a favorite asks first.
- Photos and videos you choose show a preview.
- Sent and received files moved to their own History screen, where you can search by file or device.
- A short welcome screen the first time the app opens.
- Moving between screens is animated.
- Titles shrink into the top bar as you scroll, and Search opens from its button.
- Settings are short rows that show their current value, each with its own page.
- The History button shows the progress of running transfers from the Send and Receive screens.
- A failed transfer is announced on whichever screen you are on.
- Long names, large text and narrow screens fit better.
- The shelf is gone. What was on it is no longer shown or shared, but its files stay in the app's private storage.

The SDK:

- A received file no longer stays on "connection lost" after it was saved, when the connection closes right at the end.
- `FolderDestination`: files that arrive at the same time no longer make each other fail.

## 0.4.0

The app:

- Send files, folders and text to any device on the same network, without pairing. The other person is asked first. Paired devices are now called favorites: they also work from other networks, share the clipboard and shelf, and can send without asking.
- Works with LocalSend: each app sees the other and can send to it. You can turn this off in Settings.
- **While it runs, the app now shows this device's name to everyone on the network.** Turn off "Visible to everyone nearby" in Settings to stop that.
- New Send and Receive tabs. Choose what to send, then tap everyone who should get it.
- Every transfer shows its time. Tap one for its start and end, speed, files and folder.
- Choose this device's name.
- Connection details show the speed, lost packets, network type and more, with a report you can copy.
- It reconnects and resumes sooner after a network change, and prefers Wi-Fi over mobile data.
- On Android, Quit now ends the app.

The SDK:

- `guestPermissions`, `relay.guests` and `relay.connectNearby(…)` let devices on the same network use chosen services without pairing. Nothing is open to them unless you set it.
- Connection statistics, and paths that say which kind of network they use.
- Two STUN servers by default instead of one: Cloudflare's and Google's.
- Streams can have a priority: `StreamOptions(priority = …)`, and `transfers.send(…, priority = …)`. A higher one always goes first. Relay's own control messages are now `High`; everything else stays `Normal` unless you change it.
- Datagrams: small packets that aren't resent if they get lost, with `relay.onDatagrams(…)` and `relay.datagrams(…)`, or in a service. At most 1,100 bytes. `send` says whether each one was sent. If the other device has an older version, opening fails with the new error `Unsupported`.
- Embedded Tailscale, off unless you ask for it: `direct { tailscale { … } }` joins a Tailscale or Headscale network from inside the app to find your devices. Data still goes over a direct path only.
- Tailscale is also in the app, under Settings, Other networks. In `relay` and `relay-mcp` it is `--tailscale`, and `relay-mcp login` joins first. Each also takes the address of a Headscale server.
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
