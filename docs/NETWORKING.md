# Networking

## Finding devices

| Way | How | Notes |
|---|---|---|
| LAN | mDNS service `_relay._tcp`, and addresses exchanged on earlier connections | Mutual TLS over TCP |
| Existing Tailscale or Headscale | The same listener, reached at the device's Tailscale address | Signaling only. Not verified yet |
| Tailcat | Public relays run by Tailscale | Rate-limited, no uptime promise. The address is secret and stable across restarts |

Paired devices exchange current addresses each time they connect.

## Direct path

STUN defaults to `stun:stun.cloudflare.com:3478`; change it with `stunServers(…)`. There is no TURN.

Interfaces that may carry data: `en*` on macOS; `en*`, `eth*`, `wl*` on Linux; on Android, networks the system reports as Wi-Fi, mobile or Ethernet and not VPN. Unknown desktop interfaces are refused.

`DataPath.kind` is `DirectLan` if the peer's address is private or on this device's subnet, otherwise `DirectInternet`. Both are direct.

## Limits

- Two symmetric NATs, common with some mobile carriers, can't connect without IPv6.
- On IPv6-only mobile networks, only IPv6 candidates are offered.
- One QUIC session on loopback reaches about 13 MB/s, and 66 MB/s at a simulated 4 ms round trip. The cause isn't established.
