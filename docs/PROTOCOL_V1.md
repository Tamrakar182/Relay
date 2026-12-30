# Protocol v1

`protocol/vectors.json` holds encodings made independently of both implementations. Go and Kotlin tests check against it.

## Identity

Ed25519. Device ID: SHA-256 of the 32-byte public key, in lowercase base32 without padding (52 characters).

## Signaling

A four-byte length and a JSON object per signal: `offer`, `answer`, `candidate`, `end_of_candidates`, `cancel`, `failed`. At most 2 KiB per signal and 256 KiB per channel. Relay candidates are an error.

## Session

QUIC with TLS 1.3, ALPN `relay/1`, both sides authenticated.

## Frames

One type byte, a four-byte big-endian length, then a body of at most 1 MiB. Bodies are proto3-compatible: unknown fields are skipped and defaults aren't written. JSON is used only for applications' own payloads.

| Type | | Type | |
|---|---|---|---|
| 1 | HELLO | 17 | ACK |
| 2 | HELLO_ACK | 24 | REQUEST |
| 3 | PAIR_REQUEST | 25 | RESPONSE |
| 4 | PAIR_RESPONSE | 32 | TRANSFER_OFFER |
| 5 | HINTS | 33 | TRANSFER_ACCEPT |
| 6 | GOODBYE | 34 | TRANSFER_REJECT |
| 7 | STREAM_OPEN | 35 | TRANSFER_FILE |
| 8 | STREAM_ACCEPT | 36 | TRANSFER_RESUME |
| 9 | ERROR | 37 | TRANSFER_CHUNK |
| 10 | SERVICES | 38 | TRANSFER_FILE_END |
| 11 | PAIR_NONCE | 39 | TRANSFER_COMPLETE |
| 16 | EVENT | 48 | STREAM_DATA |
| | | 49 | STREAM_CLOSE |

The dialer opens a control stream with HELLO, which stays open for HINTS and SERVICES. SERVICES replaces the list from HELLO and is sent whenever it changes. Every other stream starts with STREAM_OPEN naming a service, answered by STREAM_ACCEPT or ERROR. Errors are the names in `RelayError`; unknown ones read as `Internal`.

HELLO field 9 lists optional features. The only one so far is `datagrams`. An older version skips the field and doesn't send it.

HELLO field 10, `guest`, asks for a link without pairing. The other side agrees only while it is visible and offers something to guests, and lists only those services. HELLO_ACK uses the same field to say that it takes guests.

## Pairing

With an invitation: PAIR_REQUEST carries its secret, and the other side answers PAIR_RESPONSE.

With a device nearby, whose HELLO_ACK says `visible`, there is no shared secret:

1. The dialer sends PAIR_REQUEST with `commitment = SHA-256("relay-nearby-v1\n" + dialer ID + "\n" + other ID + "\n" + nonce)`.
2. The other side answers PAIR_NONCE with 16 random bytes, or PAIR_RESPONSE if it's busy or not visible.
3. The dialer sends PAIR_NONCE with its own nonce, which must fit the commitment.
4. Both show six digits made from both IDs and both nonces, dialer's first, and a person on each side compares them.
5. Each side sends PAIR_RESPONSE. The dialed side saves the pairing and says yes last.

## Messages: `relay.messaging`

EVENT frames on a lasting stream, each confirmed by an ACK with the message ID. A receiver remembers the last 4096 IDs per sender and answers repeats without handling them again. This memory is lost when the app restarts. A message saved by the sender keeps its ID and time across restarts and is an ordinary EVENT otherwise.

## Calls: `rpc:<method>`

One stream per call: REQUEST, then RESPONSE or ERROR. The caller cancels by closing the stream.

## Streams: `stream:<name>`

STREAM_DATA frames in both directions, one item each. STREAM_CLOSE says that a side has nothing more to send; it still receives. When the handler ends, its side sends STREAM_CLOSE or ERROR and finishes the QUIC stream. A QUIC stream that ends without STREAM_CLOSE was abandoned.

## Datagrams: `datagram:<name>`

Only if both sides announced `datagrams`. STREAM_OPEN field 4 is a number above 0, chosen by the opener, that is in use for no other exchange it opened on this connection. Without it, the answer is the error `Unsupported`.

Each QUIC datagram is a varint, then at most 1,100 bytes. The varint is twice the number when the opener sends, and one more than that when the other side does. Unknown numbers are dropped, and so are datagrams from a device that has lost the permission. The stream carries nothing after STREAM_ACCEPT except a final ERROR. When it ends, so does the exchange.

## Services

Version `v` of service `ns` is advertised as `service:ns/v`. Its messages, calls, streams and datagrams are named `ns/v/<name>`. All need the service's permission.

## Clipboard: `stream:relay.clipboard`

One stream per clip. The first item is a header with the ID, origin, sequence, time left and the sizes of the text, HTML and image, which follow in that order, split into items. At most 16 MiB. A new clip's sequence is one more than the highest seen. The highest sequence, then the highest origin ID, is what every clipboard shows.

## Transfers: `relay.transfer`

1. The sender sends TRANSFER_OFFER with a transfer ID, chunk size (256 KiB) and files.
2. The receiver answers TRANSFER_ACCEPT with how many files and chunks it already has.
3. For each file: TRANSFER_FILE, chunks (32-byte SHA-256, then data), TRANSFER_FILE_END.
4. TRANSFER_COMPLETE.

Each side keeps a chain: `chain = SHA-256(chain + chunk hash)`, starting from 32 zero bytes. To resume, the sender hashes what the receiver already has and sends the chain in TRANSFER_FILE. If it matches, the receiver answers with the next chunk; if the file changed, with 0, and it starts over. The chain is compared again at the end of each file.
