# Decisions

**1. Go engine behind a small C interface, with JNI in the same library.** Pion, quic-go and Tailcat are Go. GoMobile would add a second binding layer for Android only.

**2. Direct path or failure.** No relay fallback, even as an option, so an application can't turn it on by accident.

**3. Interfaces are approved, not just candidates.** Rejecting relay candidates isn't enough: a host candidate on a VPN interface can still be relayed underneath.

**4. On Android, the system says which networks are physical.** A name allowlist missed `radio0`, and vendors choose names freely. Tunnel names are still refused as a second check. Desktop keeps the allowlist, because there is no equivalent source.

**5. A new session after a network change, not QUIC migration.** Migration would need a second ICE path under a live QUIC connection. Resuming at the message and transfer level is needed for restarts anyway.

**6. Verified prefix instead of a bitmap for transfers.** Chunks arrive in order on one stream, so the state is a count and a hash.

**7. Handlers finish even if the link drops.** Stopping one halfway would run it again when the message is resent.

**8. The Tailscale version is pinned** to the one Tailcat is built against, because Tailcat reaches into its internals.

**9. Fewer modules than first planned.** A module is split out when something needs it separately.
