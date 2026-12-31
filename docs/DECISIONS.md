# Decisions

**1. Go engine behind a small C interface, with JNI in the same library.** Pion, quic-go and Tailcat are Go. GoMobile would add a second binding layer for Android only.

**2. Direct path or failure.** No relay fallback, even as an option, so an application can't turn it on by accident.

**3. Interfaces are approved, not just candidates.** Rejecting relay candidates isn't enough: a host candidate on a VPN interface can still be relayed underneath.

**4. On Android, the system says which networks are physical.** A name allowlist missed `radio0`, and vendors choose names freely. Tunnel names are still refused as a second check. Desktop keeps the allowlist, because there is no equivalent source.

**5. A new session after a network change, not QUIC migration.** Migration would need a second ICE path under a live QUIC connection. Resuming at the message and transfer level is needed for restarts anyway.

**6. Verified prefix instead of a bitmap for transfers.** Chunks arrive in order on one stream, so the state is a count and a hash.

**7. Handlers finish even if the link drops.** Stopping one halfway would run it again when the message is resent.

**8. The Tailscale version is pinned** to the one Tailcat is built against, because Tailcat reaches into its internals.

**9. Streams aren't resumed.** Only the application knows where a stream of its own should continue. A lost link is reported as different from a clean end.

**10. One registration per service version.** Handlers for two versions can differ freely, and the caller picks the highest version both know.

**11. The Mac's clipboard is watched through `osascript`.** Java shows neither the change count nor the marker for secrets, and polling without the marker would send passwords.

**12. Fewer modules than first planned.** A module is split out when something needs it separately.

**13. Beside a VPN on Android, follow the system's routes and check them.** Binding to Wi-Fi is forbidden there, but Android still sends what the VPN doesn't claim over Wi-Fi. Refusing to connect made Relay useless next to Tailscale. Checking the source address of the route for each destination keeps the rule that a VPN never carries data, without going around the VPN.

**14. Saved messages are a separate call.** `send` waits for a receipt and `enqueue` returns once the message is on disk, so an application always knows which promise it has. Each device and channel has its own line, because a channel nobody listens to could otherwise hold up everything for a week.

**15. Nearby pairing is a separate way in.** `approvePairing` may be set to always agree, which is fine for an invitation but would let in anyone on the network here. So `beVisible` takes its own question, and both sides have to answer one.

**16. Nearby devices are asked for their name.** Announcing names over mDNS would show them to everyone all the time. Asking works only while the device is visible. The example app announces its name anyway while LocalSend devices are on, because LocalSend works that way.

**17. The shelf was removed.** It kept items on one device for the others to fetch. Sending directly covers the same need.

**18. Priorities are strict, and only control messages use one by default.** A higher level always goes first, so a busy `High` stream can starve a `Low` one. That is QUIC's own scheme and needs nothing from the other device, because each side orders only what it sends. Transfers stay `Normal`, so their speed beside other streams didn't change without anyone asking.

**19. Datagrams belong to a stream.** The stream carries the permission check, the version and the ending, so datagrams get the same rules as everything else. Support is announced in HELLO, because older versions would drop datagrams silently.

**20. Datagrams leave room for streams.** quic-go sends datagrams before any stream, so a flood of them slowed a 4 MiB transfer on loopback to half a minute. The engine sends them in small batches and pauses after each. A flood therefore loses datagrams, and `send` reports `Dropped`.

**21. Embedded Tailscale is one more way to find devices, not a path for data.** Tailscale may relay through DERP without saying so. Its node therefore carries only signaling, over the same mutual TLS as on the LAN, and ICE still needs a physical interface. The cost is that a tailnet can't rescue a pair of networks that block direct connections.

**22. Embedded Tailscale is in the same library.** Tailcat already links most of it, so leaving out its unused features (`scripts/tailscale-tags.sh`) made the library smaller than before, and a second library isn't needed. Its log upload is left out of the build as well. Keys in environment variables such as `TS_AUTHKEY` are refused, so a device joins only the network the application chose.

**23. The example app follows LocalSend's model.** Devices on the same network see each other by name and send without pairing, and the receiver is asked each time. Pairing became "favorites": it adds sending from other networks, the shared clipboard, and files without a question.

**24. Guests are links without trust.** A device that isn't paired gets only `guestPermissions`, only while the other one is visible, and never over a `DirectInternet` path. Nothing about it is saved. The application asks the person about each transfer, because the name a guest shows proves nothing.

**25. LocalSend's protocol lives in the example app, not the SDK.** It is HTTPS over TCP with certificates nobody vouches for, and can't resume. Keeping it out leaves the SDK's promises unchanged. Relay devices recognise each other in it and use Relay's own protocol instead.

**26. Quick Share works over Wi-Fi only.** It is in the Android app too, so that Relay reaches phones without Relay; a phone with both can be listed twice. Its other ways of connecting need Bluetooth or Wi-Fi Direct, which macOS doesn't offer to apps in the form needed. Android also hides until it hears a Bluetooth signal that macOS can't send and the Android app doesn't, so the app shows a code to scan instead. Relay devices mark their announcement and leave each other out of this list.
