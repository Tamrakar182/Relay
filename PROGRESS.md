# Progress

Updated 2027-01-02. "Verified" means a test or a run on the named system showed it. Everything else
is under "Not verified" or "Not built".

## Phase 0 gate: passed

| Question                       | Result                                                                                                                                                   | Evidence                                    |
|--------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------|
| QUIC over an ICE path          | Works                                                                                                                                                    | `native/relaynet/session` tests             |
| Tailcat carries signaling only | A private DERP relay carried 0 bytes during a 100 MiB transfer                                                                                           | `TestPayloadNeverUsesTheRelay`              |
| Direct-only is enforced        | VPN interfaces and relay candidates are refused. A socket that can't be bound to its interface sends only where the system's own route leaves through it | `route`, `coordination` and `session` tests |
| Go engine from Kotlin          | Works on macOS arm64 and Android arm64 emulators                                                                                                         | `RelayNetTest`                              |

## Verified

| What                                                                                                                                                                                             | macOS arm64                                                                                   | Android emulator, API 29 and 37                                  |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|------------------------------------------------------------------|
| Pairing, messages, file transfer over the real engine                                                                                                                                            | Yes                                                                                           | Yes                                                              |
| mDNS finds a device that moved to another port                                                                                                                                                   | Yes                                                                                           | Yes, two instances on one emulator                               |
| Mac and Android: pairing, message with receipt, 60 MB file, pause and resume                                                                                                                     | Yes                                                                                           | Yes, over LAN and over public Tailcat relays                     |
| Streams and services over the real engine: endings and errors arrive (200 rounds), hanging up cancels the handler                                                                                | Yes                                                                                           | Yes                                                              |
| Messages beside a bulk stream                                                                                                                                                                    | Median 0.7 ms, worst 5 ms                                                                     | Median under 3 ms, worst 11 ms                                   |
| Coordination over an existing Tailscale network, data direct on `en0`                                                                                                                            | Yes, as the receiver                                                                          | Yes, API 29 as the caller                                        |
| Pairing with a device nearby, without a code, found over real multicast                                                                                                                          | Two instances on one Mac                                                                      | Two instances on one emulator                                    |
| Clipboard module: read, write, change events, secret marker                                                                                                                                      | On private pasteboards only                                                                   | Yes, while focused                                               |
| Example app: pair by scanning a QR code in the app                                                                                                                                               | -                                                                                             | Emulator with a still picture as its camera, API 37              |
| Example app: pair from a link, receive a clip and a 20 MB file, through its screens                                                                                                              | As the sender, without its window                                                             | Yes                                                              |
| Example app in the background: receives a file and notifies after going Home; receives another in forced deep idle with the screen off                                                           | -                                                                                             | Yes                                                              |
| Example app beside another app's VPN that can't be bypassed and carries only its own addresses, like Tailscale's: pairs, receives a clip and a 20 MB file                                        | -                                                                                             | Yes, `scripts/test-vpn.sh`                                       |
| Received files land in Pictures, Movies, Music or Downloads, resume after reopening, and never replace one with the same name                                                                    | -                                                                                             | Yes, `SharedStorageTest`                                         |
| Example app sends a folder chosen with Android's own picker: nested folders, an accented name, an empty file                                                                                     | As the receiver                                                                               | API 29                                                           |
| Example app starts by itself after a restart, and only if asked to                                                                                                                               | The packaged app writes and removes its login item and starts hidden. No real login was tried | Yes, by restarting the emulators; staying off was seen on API 29 |
| Example app remembers finished transfers after a restart                                                                                                                                         | In a test, on a simulated network                                                             | Same code                                                        |
| Example app: Quick Settings tile sends the clipboard while another app is in front                                                                                                               | -                                                                                             | Yes                                                              |
| Example app: global shortcut Control-Option-V                                                                                                                                                    | macOS accepts it and its event reaches the app. The keys themselves weren't pressed           | -                                                                |
| The packaged library used by a separate project (`samples/desktop`): pairing, message, call, file between two processes                                                                          | Yes                                                                                           | Not tried                                                        |
| Example app's window: files dropped on a device or beside it are sent, closing it leaves the app in the menu bar and still receiving, or ends it if background running is off                    | Yes, with drop events made by the test                                                        | -                                                                |
| Release files: the Mac app starts from its disk image, the signed APK installs and opens, the command-line tool and MCP server run when unpacked, and a separate project builds with the SDK zip | Yes                                                                                           | API 37                                                           |
| Wi-Fi lost during a transfer: reconnects over the mobile interface and resumes                                                                                                                   | Yes                                                                                           | Yes, over LAN and over Tailcat                                   |

File contents were compared by SHA-256 computed separately on each side.

On a OnePlus phone (CPH2487, Android 16) and a Mac, with Tailscale off on the phone: pairing,
clipboard and file sending work in the example app, as reported by its user. With Tailscale on,
Android refuses sockets on Wi-Fi with `EPERM`, and connecting used to fail. The change that handles
this passed on emulators and **hasn't been tried on the phone yet**.

On the same phone and Mac, 2026-12-29, with the Tailscale app on both: on one Wi-Fi, found only through
the existing tailnet, a 60 MB file went directly over `wlan0` with the right checksum
(`scripts/test-cross-device.sh <serial> tailscale`). On two different Wi-Fi networks the example app
connected, as reported by its user. With the phone behind another phone's hotspot it failed with no
direct path; Tailscale itself only got through over its relay there.

With the Tailscale app off on both, each logged in to a real tailnet from the example app, and the Mac
received the phone's embedded address. A 40 MB file from the phone's app arrived intact in 21 s on
2.4 GHz Wi-Fi, found over the local network. With the Mac then on another Wi-Fi, they found each other
through embedded Tailscale and connected directly over the internet, at 12 to 16 ms.

On the same two networks, the test app on the phone paired with the Mac and sent 10 MB through Tailcat
only, over a direct internet path. The example app could not be reached that way after pressing Quit on
the phone: the process stayed alive with no connections. Quit now ends it, checked twice on the phone, and
the reopened app answered over Tailcat. The example app itself then connected over public IPv6, and took
about a minute for 20 MB, which is not explained yet. On a simulated 14 ms link the engine moves 82 MB/s
without loss, 2.1 MB/s with 0.5% of packets lost and 0.4 MB/s with 6%, so lost packets could explain it.
Loss on the phone hasn't been measured.

On a simulated network, on the JVM only: saved messages that outlast a restart, stay in order and
arrive once while links flap, clipboard sync without echoes, simultaneous copies settling on one
(8,000 at random moments; before the fix, about 1 in 600 left the two clipboards different), expiry,
pins after a restart, two app models against each other, both people having to agree when pairing
nearby, a changed nonce being refused, the MCP tools with their confirmations and allowed
folders, stream backpressure and rate limits, service versions and withdrawal, permissions,
single-use and expiring invitations, simultaneous dials, message order and de-duplication while
links flap, expiry, RPC timeouts and cancellation, resume after both apps restart, changed source
files, full disk, cancelling from either side, unsafe paths.

On a simulated NAT: hole punching works for port-restricted pairs and for symmetric to open; two
symmetric NATs fail closed.

The shrunk and signed Android release build pairs, receives files and shares the clipboard on
emulators with Android 10 and 17 (`AppOnDeviceTest`). The app inside the DMG starts on the Mac that
built it. The Homebrew formulas and cask install v0.1.0 from its release; the command-line tool
starts and the MCP server answers a client's first message.

On GitHub, `ci.yml` runs the engine's Go tests on Linux, the simulated-network tests and the Android build.
It no longer tests the real engine on an emulator, because those tests kept failing there: a speed test ran
out of time, and a device was sometimes refused when it dialed within milliseconds of the invitation being
made. The second has not been fixed. Here, `StreamsTest` and `EndToEndTest` passed 6 of 6 runs on an Android 10
emulator, and 3 of 6 whole runs passed while an emulator and a phone were tested at once. `release.yml` published 0.1.0 to 0.5.0. The Mac
files and Homebrew were updated by hand from a Mac up to 0.4.0; 0.5.0 has no Mac files. The first try at 0.5.0 published nothing: its workflow
stopped at `endingOnEitherSideReachesTheOther`, described below. On Maven Central there is only the
SDK 0.2.0.

Since 0.3.0, on the Mac and on emulators with Android 10 and 17:

- Stream priorities: beside a 100 MB stream over the real engine, a second one moved 95 to 103 MB with
  equal priority and 32 to 71 MB with a lower one. Loopback is limited by the processor, so the gap is
  smaller than on a slow network. On the simulated slow network the higher one goes first.
- Datagrams beside a bulk stream: 299 or 300 of 300 came back, in 1.4 to 2.5 ms (median). A flood of
  them no longer stops transfers.
- Embedded Tailscale: two devices found each other over a fake control server and sent data directly.
  In the engine's tests on the Mac, 50 MiB put nothing on the relay or the tailnet, an unpaired device
  on the tailnet was refused, and a saved device rejoined without a key.
- Embedded Tailscale in the apps, on the Mac with a fake control server: two copies of `relay` paired and
  sent a file, also after a restart without a key. `relay-mcp` logged in and served.
- The published SDK 0.2.0 and this version, as separate processes on the Mac, in both directions:
  pairing, message, call, stream and file. Datagrams fail there with `Unsupported`.

- Reconnecting, on the Mac and an Android 11 emulator: with Wi-Fi turned off during a 60 MB transfer, the
  emulator was connected over its other interface 1 second later and the file arrived intact. A device whose
  saved address was dead was found over Tailcat's public relays. One dead STUN server out of two doesn't
  slow down hole punching on a simulated NAT. Resuming a file no longer reads the sent part again, if the
  source has a modification time; files picked on Android have none.

- Connection statistics (bytes, packets sent and lost, round trip, setup times), on the Mac over the real
  engine. The example app shows them under connection details and in its report, `relay_test_connection`
  returns them, and each ended connection leaves a `connection` event in the trace.

- Paths say whether this device uses Wi-Fi, mobile data or a cable, and IPv4 or IPv6: Wi-Fi on the Mac,
  Wi-Fi and mobile on an Android 11 emulator, all over IPv4.

- Sending without pairing, 2026-12-30. Between Relay devices only on a simulated network: discovery, asking,
  declining a second request, files, text, resuming after drops, and hiding. With the real LocalSend 1.19.1
  command-line tool on the Mac, over real multicast: found each other, and text, a 20 MB file and folders
  arrived in both directions. From the Android 11 emulator, through the app's screens, a 6 MB file reached the
  same tool by address, with the right checksum.
- Times and details of each transfer in the example app: sent and received in tests on the Mac, and a received
  file on an Android 10 emulator, including the folder it was saved in.
- The redesigned example app: `AppOnDeviceTest` on emulators with Android 10 (debug build) and Android 17
  (release build), and `WindowTest` on the Mac.

The native libraries got 1 to 3% smaller, because unused Tailscale features are left out.

- Quick Share, 2026-12-31: between two instances on one Mac over real multicast, files in folders, text, declining,
  cancelling from either side and malformed input. With a OnePlus on Android 16, by hand on one Wi-Fi
  network: a file in each direction. From the Android app on that OnePlus with another phone's
  Quick Share, by hand: both directions. `QuickShareOnAndroidTest` on emulators with Android 10 and 17.

- The app's second redesign, 2026-12-31: `AppOnDeviceTest` on an Android 10 emulator (debug build), `WindowTest` on
  the Mac, and pictures of every screen, including long names, 1,200 files and large text on a narrow screen.
  Previews of a PNG, a HEIC photo and an MP4 on emulators with Android 10 and 17, and of PNG and HEIC on the Mac.

- Choosing where received files are saved, 2026-12-31: `SaveFolderOnDeviceTest` on emulators with Android 10 and 17
  (debug and release builds), with Android's own picker: nested folders, a repeated name, a 150 MB file resumed after the app was
  killed, and going back to the usual place once the folder is gone. On the Mac only in tests on a simulated network.

- The camera no longer starts when pairing from a link ends: under load, on a simulated network on the Mac, it did in
  14 of 52 runs before the fix and in none of 52 after.

- The iPhone app, 2027-01-02, in the iOS 27 simulator: paired with the Mac app from a link, received a 60 MB file intact,
  sent a photo from Apple's picker, and reconnected and received after 20 seconds in the background. A Mac read the code it
  shows. `EndToEndOnIosTest` and `OtherAppsOnIosTest` cover the engine, LocalSend and Quick Share there, against themselves.

## Not verified

- The iPhone app on a real iPhone or iPad, and on any iOS before 27: scanning with the camera, finding devices over real Wi-Fi,
  mobile data, Tailscale, and installing it with AltStore, SideStore or Sideloadly.
- The iPhone app with LocalSend's own apps or an Android phone's Quick Share.
- Choosing the save folder on a real phone, on a memory card, on Android 8 and 9, and with the Mac's own picker.
- The app's second redesign on a real phone, and its release build on Android beyond building it.

- Quick Share with a real phone: text, several files, cancelling, and the code that the phone scans.
  `QuickSharePhoneTest` hasn't been run.
- Sending without pairing between two Relay devices over the real engine or on real devices.
- LocalSend's own apps on phones and computers: only its command-line tool was tried. Also untried: its PIN,
  finding devices from Android by multicast (an emulator's network doesn't pass it), and receiving from
  LocalSend on Android, where only the device's description was fetched.
- What staying visible in the background costs in battery on a phone.
- Notifications for requests from other devices, on Android and the Mac.
- `AppOnDeviceTest` can't run on this Mac's Android 11 emulator. That image reports a window that ends too
  early, also for Android's own Settings, so the test can't find the tabs.
- Telling Wi-Fi from a cable on Linux and Windows, where it only compiles, and a cable or IPv6 anywhere.
- Connection statistics on Android and on a network that really loses packets.
- Faster reconnecting on a real phone, and what the added network checks cost in battery.
- Embedded Tailscale with Headscale, and its battery use.
- The example app's own device name on real devices and in a real tailnet. In a test on a simulated
  network, a new name reached a paired device after a restart.
- `endingOnEitherSideReachesTheOther` fails now and then on the Mac (1 in 15 runs before the device
  name change). It expects a datagram sent just before the end to arrive, and it sometimes doesn't.
  It also stopped the first try at releasing 0.5.0 on GitHub, and hasn't been fixed.
- Two other tests failed once each on GitHub and passed in other runs: `connectionsAreCountedAndSummedUpWhenTheyEnd`
  and `aHigherPriorityGoesFirst`. The causes weren't looked into.
- `WindowTest` failed once while a release build ran beside it, and passed 4 of 4 runs alone.
- Priorities and datagrams on a real network. Their numbers come from one computer.
- On the Android 10 emulator, the slowest message beside a bulk stream took 96 ms in both runs, more
  than the 11 ms measured earlier. The median was 5 to 6 ms. The old version wasn't measured again
  there. On the Mac, old and new are equal.
- On an Android 17 emulator that had just started and still used `eth0`, finding devices over mDNS
  timed out, also with the engine from 0.3.0. On its Wi-Fi it passed.

- A physical phone with Tailscale on, a real mobile network, a real NAT. The emulator's "mobile"
  interface reaches the Mac through the same computer.
- Windows and Linux. The engine compiled for both early on, but has never run there.
- Android's own "block connections without VPN" setting.
- mDNS between two separate machines, so also pairing with a device nearby from a real phone.
- The MCP server with a real MCP client, or with a real device. Its tests speak the protocol
  themselves, on a simulated network. The installed program was started, listed its tools, refused a
  second copy and ended with its client.
- The Mac's real clipboard, kept out of the tests on purpose. The system camera opening an
  invitation.
- `AndroidStore`, `Uri.asSource`, files above 4 GB, battery use, and how phone makers' own battery
  savers treat the background service.
- The Mac's own folder picker, opened from "Send a folder".
- `mac-app.yml` on GitHub. It was started once, for 0.1.0, and cancelled before it got a Mac. In an
  earlier workflow the engine passed on a Mac there. The Mac commands passed on the owner's Mac.
- Which of the runs above were repeated after the example app's redesign in 0.3.0. It isn't recorded.
- `discoveryFindsAMovedDevice` timed out once on GitHub's emulator. It never failed here in 38 runs,
  some with the emulator's processors kept busy. A restarted device now announces a new name, which
  removes the likeliest cause, but that isn't proven. CI keeps the device's log if a test fails.
- Opening the released Mac app after downloading it, when macOS checks it. Installing the released
  files on real devices.
- Files dragged by hand from the Finder, the look of the menu bar icon, and Mac notifications.
- Throughput on a real network. On loopback on one Mac (M-series), 300 MB files go from disk to disk
  through the whole SDK at 105 to 154 MB/s (`ThroughputTest`), and the engine alone moves about 200
  MB/s. An earlier figure of 13 MB/s here could not be reproduced.

## Not built

- On iPhone: receiving in the background, and sending from other apps' share sheet.
- For LocalSend devices: plain HTTP, IPv6, sharing through a link, asking senders for a PIN, and favorites.
- For Quick Share: Bluetooth, Wi-Fi Direct, receiving installed apps or Wi-Fi passwords.
- Connecting over USB, which was dropped from the plan.
- Settings for priorities or datagrams in the example app, the command-line tool and the MCP server.
  Only the SDK has them.
- Turning Tailscale on or off in the example app without restarting it
- Applying a new device name in the example app without restarting it
- In the example app: choosing the shortcut's keys, selecting several clips. Android lets only the app in front read the clipboard, so in the background it is sent
  with the notification's button.
- Automatic clipboard capture on Windows and Linux, which can't tell secrets apart yet
- An Android sample
- Notarizing the Mac app

## Bugs found by running on real systems

- The app crashed at once on Android 11, because `BigInteger.TWO` only exists on newer versions.
- On a small phone the header of the Receive tab pushed received files off the screen.
- With Wi-Fi and mobile data both on, the one Android connected first was used, so files could go over
  mobile data. Mobile data is now the last choice: on the emulator, 4 of 4 runs chose it before and 0 of 3 after.
- A file edited while it was being sent could arrive as a mix of both versions. It now fails with
  `SourceChanged`. Files picked on Android still can't be checked.
- A paired device kept showing the name the other one had when they paired.
- Embedded Tailscale couldn't start on Android 17, because apps there may not list network
  interfaces. It now gets them from Android, like the rest of the engine.
- A flood of datagrams slowed streams almost to a stop, because QUIC sends datagrams first.
- A call or stream the other device refused could fail with `ConnectionLost` instead of the reason,
  if the refusal came while the request was still being sent.
- The Android app would have installed on 32-bit phones, which the engine isn't built for.
- The notice that a file had arrived stayed until tapped and held back later ones.
- The lock that keeps a second copy of the command-line tool or the desktop app from starting could
  vanish once Java cleaned up memory.
- A device that dialed right after pairing could be refused, because the transport heard of it a
  moment later.
- Gradle answered device tests with the result from another device. Tests turned on by a `RELAY_`
  variable now always run.
- With a VPN app such as Tailscale on, Android forbids binding to Wi-Fi even for traffic the VPN
  leaves alone, so nothing could connect.
- A password could be sent as an ordinary copy if it was copied right after something else, or
  marked as secret only after the pasteboard changed.
- The device joining showed no verification code until after the other had approved it.
- A device that paired and stopped at once forgot how to reach the other.
- Android 10 resolves one mDNS service at a time per app. A failed resolve was never retried, so two
  Relay instances in one app could miss each other for good.
- Android 10 names its mobile interface `radio0`, which the name allowlist refused. Android's own
  network types now decide.
- Closing a stream right after finishing it lost unacknowledged data.
- Stopping during a trust update crashed the process.
- A file chunk that landed just after a cancel undid the cancel.
- A message handler interrupted by a lost link ran twice.
