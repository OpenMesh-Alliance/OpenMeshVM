---
id: SEC-016
title: "Bound pre-authentication frame memory and handshake slots"
category: bug
severity: high
status: fixed
labels: [security, transport, handshake, memory]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:42"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:216"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:239"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:301"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:412"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:24"
created: 2026-12-01
---

## Description

An accepted connection can declare and send a frame up to `Codec.MAX_BYTES` (16 MiB) before the
`HELLO` identity is checked. Up to 1,024 pre-auth connections are accepted, each with a 5 s
handshake timeout, so an unauthenticated client can allocate hundreds of MiB and OOM the node
before any allowlist decision.

## Reproduction

1. Start a `TcpTransport` with `maxInboundConnections(36)` under `-Xmx128m`.
2. Open 32 sockets, send `int 16*1024*1024` followed by 8 MiB of payload, and never send `HELLO`.
3. Observe `OutOfMemoryError` in `readFrame` before the handshake check.

## Expected

A pre-auth frame is bounded by a small handshake cap (or a pre-auth concurrency/memory budget);
handshake failures, including `Error`, close the socket and release the accept slot.

## Actual

`readFrame` grows the payload as bytes arrive up to 16 MiB for every pre-auth connection.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:42` — 1,024 inbound slots.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:216` — slot taken on accept.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:239` — handshake before identity.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:301` — first frame read pre-auth.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:412` — frame grows to declared length.
- `src/main/java/org/openmesh/vm/transport/Codec.java:24` — 16 MiB maximum.

## Acceptance Criteria

- [ ] 32 concurrent partial max-size pre-auth frames cannot exhaust a 128 MB heap.
- [ ] Every handshake failure path, including `Error`, closes the socket and releases the slot.
- [ ] The project's build and test suite pass.

## Fix

The first (pre-auth) frame is capped at 64 KiB via a new `readFrame(..., maxBytes)` overload; the
authenticated path keeps the 16 MiB `Codec.MAX_BYTES` cap. `serveAccepted` now closes the socket
and releases the accept slot in `finally`, including when an `Error` escapes. Added
`TcpTransportTest.rejectsOversizePreAuthFrameBeforeAllocatingIt`.

Verification: `.\mvnw.cmd test` → 118 tests, 0 failures.
