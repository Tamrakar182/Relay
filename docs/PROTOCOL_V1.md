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
| 16 | EVENT | 38 | TRANSFER_FILE_END |
| | | 39 | TRANSFER_COMPLETE |

The dialer opens a control stream with HELLO, which stays open for HINTS. Every other stream starts with STREAM_OPEN naming a service, answered by STREAM_ACCEPT or ERROR. Errors are the names in `RelayError`; unknown ones read as `Internal`.

## Messages: `relay.messaging`

EVENT frames on a lasting stream, each confirmed by an ACK with the message ID. A receiver remembers the last 4096 IDs per sender and answers repeats without handling them again. This memory is lost when the app restarts.

## Calls: `rpc:<method>`

One stream per call: REQUEST, then RESPONSE or ERROR. The caller cancels by closing the stream.

## Transfers: `relay.transfer`

1. The sender sends TRANSFER_OFFER with a transfer ID, chunk size (256 KiB) and files.
2. The receiver answers TRANSFER_ACCEPT with how many files and chunks it already has.
3. For each file: TRANSFER_FILE, chunks (32-byte SHA-256, then data), TRANSFER_FILE_END.
4. TRANSFER_COMPLETE.

Each side keeps a chain: `chain = SHA-256(chain + chunk hash)`, starting from 32 zero bytes. To resume, the sender hashes what the receiver already has and sends the chain in TRANSFER_FILE. If it matches, the receiver answers with the next chunk; if the file changed, with 0, and it starts over. The chain is compared again at the end of each file.
