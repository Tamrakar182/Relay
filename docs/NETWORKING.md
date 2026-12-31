# Networking

## Finding devices

| Way                                | How                                                                                                                    | Notes                                                                                                                                               |
|------------------------------------|------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| LAN                                | mDNS service `_relay._tcp`, under a name that changes with every start, and addresses exchanged on earlier connections | Mutual TLS over TCP                                                                                                                                 |
| Existing Tailscale or Headscale    | The same listener, reached at the device's Tailscale address                                                           | Signaling only. Used by itself, with nothing to turn on, once the devices have connected with Tailscale running. Verified from an emulator to a Mac |
| Embedded Tailscale, off by default | A Tailscale node inside the app, on port 7411 of its tailnet address                                                   | Signaling only. Needs an auth key, or a person to open a login link. Tested against a fake control server only                                      |
| Tailcat                            | Public relays run by Tailscale                                                                                         | Rate-limited, no uptime promise. The address is secret and stable across restarts                                                                   |

The example app also finds LocalSend devices: multicast to `224.0.0.167`, port 53317, and HTTPS on the
same port. IPv4 only, and only on the interface's own subnet. If another
program holds the TCP port, it announces another one.

The app also finds Quick Share devices: mDNS service `_FC9F5ED42C8A._tcp` and a TCP port that changes
with every start. IPv4 only, on the interface's own subnet and bound to its address: on all addresses, macOS can hand out a
port that another program, such as Tailscale, already uses for IPv4.
It asks from a port of its own, so devices answer to it directly: some Wi-Fi networks don't pass a phone's multicast
answers on to the Mac. For the same reason it announces itself every 3 seconds and doesn't answer searches, which it
may not hear. On a phone, its announcement isn't looped back, so the phone's own Quick Share doesn't list it.

Paired devices exchange current addresses each time they connect.

Nearby addresses are tried first. Tailcat joins in once they have all failed, or after a second. If the
network changes or a paired device shows up at a new address, the wait before the next attempt ends.
A session whose interface is gone ends after one second on Android and four elsewhere.

## Direct path

STUN defaults to Cloudflare's and Google's public servers (`stun:stun.cloudflare.com:3478` and
`stun:stun.l.google.com:19302`), asked together, so one may be down. Each sees this device's public
address. Change them with `stunServers(…)`. There is no TURN.

Interfaces that may carry data: `en*` on macOS; `en*`, `eth*`, `wl*` on Linux; on Android, networks
the system reports as Wi-Fi, mobile or Ethernet and not VPN. Unknown desktop interfaces are refused.

`DataPath.kind` is `DirectLan` if the peer's address is private or on this device's subnet,
otherwise `DirectInternet`. Both are direct. `DataPath.ipv6` says which addresses carry the data, and
`DataPath.medium` whether this device uses Wi-Fi, mobile data or a cable, as reported by its system.
The other device may use something else. A phone sharing its mobile data over Wi-Fi counts as Wi-Fi,
and over USB as a cable.

If several networks reach the other device, a cable is preferred, then Wi-Fi, and mobile data last.

Sockets are bound to their interface. Android refuses that while a VPN that apps may not bypass is
on, such as Tailscale's. Relay then leaves the socket to the system's own routes, and before sending
to an address asks the system which source address it would use. If that isn't the interface's own
address, the VPN would carry the traffic, and nothing is sent. The answer is reused for 250 ms.

## Limits

- On Android, a VPN that carries all traffic, such as Tailscale with an exit node, makes connecting
  fail with `DisallowedPath`. The user can exclude the app in the VPN's own settings.
- Two symmetric NATs, common with some mobile carriers, can't connect without IPv6.
- On IPv6-only mobile networks, only IPv6 candidates are offered.
- One session on loopback moves about 200 MB/s, and 75 MB/s at a simulated 40 ms round trip. Packets
  stay at 1200 bytes, because the path's real limit isn't probed.
- A datagram holds at most 1,100 bytes. Nothing splits or resends it.
