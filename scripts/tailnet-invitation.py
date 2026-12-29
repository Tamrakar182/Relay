#!/usr/bin/env python3
import base64
import ipaddress
import sys

PREFIX = "relay://pair/"
HINTS = 6
TAILNETS = [ipaddress.ip_network(n) for n in ("100.64.0.0/10", "fd7a:115c:a1e0::/48")]


def varint(data, at):
    value = shift = 0
    while True:
        byte = data[at]
        at += 1
        value |= (byte & 0x7F) << shift
        if byte < 0x80:
            return value, at
        shift += 7


def fields(data):
    at = 0
    while at < len(data):
        start = at
        tag, at = varint(data, at)
        if tag & 7 == 2:
            size, at = varint(data, at)
            body = data[at:at + size]
            at += size
        else:
            _, at = varint(data, at)
            body = b""
        yield tag >> 3, body, data[start:at]


def on_tailnet(hint):
    if not hint.startswith("tcp:"):
        return False
    address = ipaddress.ip_address(hint[4:].rpartition(":")[0].strip("[]"))
    return any(address in n for n in TAILNETS)


text = sys.argv[1].removeprefix(PREFIX)
data = base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))
kept = [(number, raw) for number, body, raw in fields(data) if number != HINTS or on_tailnet(body.decode())]
if all(number != HINTS for number, _ in kept):
    sys.exit("this computer has no Tailscale address")
print(PREFIX + base64.urlsafe_b64encode(b"".join(raw for _, raw in kept)).decode().rstrip("="))
