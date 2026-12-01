---
id: SEC-018
title: "Bound the pre-authentication handshake frame before decoding it"
category: bug
severity: high
status: fixed
labels: [security, transport, handshake, resource-exhaustion]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:340"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:475"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:24"
created: 2026-12-01
---

## Description

The first frame of a connection is read with the global 16 MiB frame limit and fully decoded before the peer identity is checked against the configured members. An unauthenticated client can therefore make the node allocate a 16 MiB payload, its string copies, and the decoded message before any authentication, and an `OutOfMemoryError` escapes the `IOException | RuntimeException` handler so the socket is not closed.

## Reproduction

Open a raw socket to a node, read its `HELLO`, then send one 16 MiB `HELLO` frame as an unauthenticated id. With `-Xmx48m` the exchange ends in `OutOfMemoryError` in `Codec.readString` called from `handshake`; `serveAccepted` does not catch `Error`.

## Expected

A first frame above a small handshake bound is rejected after its length prefix, before the payload is read or decoded.

## Actual

Up to 16 MiB is read, decoded, and copied before the membership check.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:340` — handshake uses `readFrame` with the global limit.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:475` — accepts any length up to `Codec.MAX_BYTES`.
- `src/main/java/org/openmesh/vm/transport/Codec.java:24` — `MAX_BYTES` is 16 MiB.

## Acceptance Criteria

- [x] The handshake rejects an oversized first frame after the length prefix, without allocating the payload.
- [x] A regression test sends a 16 MiB first-frame length and observes the connection closed promptly.
- [x] The project's build and test suite pass.

## Fix

## Fix

`readFrame` takes a maximum length and the handshake passes a 4 KiB bound, so an oversized first frame is rejected from its length prefix before any payload allocation or decoding. The normal read path keeps the 16 MiB limit.

Test: `HandshakeFrameBoundTest.anOversizedFirstFrameIsRejectedBeforeThePayload` declares a 16 MiB frame and asserts the server closes instead of waiting for the payload. Verification: `.\mvnw.cmd test` (137 tests, 0 failures).
