# Architecture

```
 app, CLI, MCP server
    │  public API
 services · clipboard
 messaging · rpc · streaming · transfer   relay/*
    │  openStream / serve
 core: identity, pairing, permissions, reconnecting, tracing
    │  RelayTransport
 transport/direct      or      SimulatedNetwork (tests)
    │  JNI
 relaynet (Go): signaling → ICE → QUIC
```

**Core** doesn't know how devices connect. It asks a `RelayTransport` for links, and a link gives it streams. Every feature is a named service on top of streams, so a new one needs no change to core.

**Connecting** happens in this order:

1. Find the peer: all known local addresses and mDNS results at once, over embedded Tailscale if it's on, then Tailcat.
2. Exchange ICE candidates over that channel, which can carry nothing else.
3. ICE picks a direct path. The engine checks that it uses an approved interface.
4. QUIC runs on it, with both devices' keys verified.
5. Core exchanges `Hello` frames and checks namespace, version and pairing.

**Losing the network.** When ICE loses the path, the link is `Paused` and nothing is sent. If it doesn't return, the link ends and core dials again with backoff. A link never moves between networks: a new one is negotiated, and messages and transfers continue on it.

**Two dials at once** produce two links. Both devices keep the one started by the lower device ID and let streams on the other finish.

**The native boundary** is a C interface with integer handles and error codes. Blocking calls take a cancellation handle, which Kotlin triggers when a coroutine is cancelled. Go never calls into the JVM. File data crosses in direct buffers.
