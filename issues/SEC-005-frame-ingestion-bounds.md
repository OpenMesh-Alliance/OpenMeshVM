---
id: SEC-005
title: "Bound frame ingestion and close every failed handshake"
category: bug
severity: high
status: fixed
labels: [security, resource-exhaustion, transport]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:306"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:222"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:138"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:153"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:23"
created: 2026-11-30
---

## Description

`readFrame` allocates the declared frame length before reading any payload, the socket has no read timeout after the handshake, and the accept loop has no connection cap. A client can open N connections, send only a 4-byte length prefix declaring 16 MiB, and pin heap without sending data. A malformed first frame also throws out of `serveAccepted`/`ensureSession` without closing the socket, leaking descriptors.

## Reproduction

- 20 connections each send a 16 MiB length and no payload: `usedHeapMB=346` of `512`.
- Send a first frame with length `-1` repeatedly; each accepted socket is left open and the virtual thread exits with an uncaught exception.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\om-security-r2\FrameAllocRepro.java`; malformed handshake is static/reproducible with a raw socket.

## Expected

Frame payloads are streamed or read in bounded chunks with a read deadline, inbound connections are capped, and every handshake failure closes the socket and logs at the transport boundary.

## Actual

`new byte[length]` happens before `readFully`, timeout is 0 after handshake, accepts are unbounded, and `ProtocolException` during handshake escapes the close path.

## Evidence

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:306` — preallocates declared length.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:222` — `setSoTimeout(0)` after handshake.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:138` — unbounded accept loop.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:153` — `serveAccepted` catches only `IOException`.
- `src/main/java/org/openmesh/vm/transport/Codec.java:23` — 16 MiB maximum frame.

## Acceptance Criteria

- [ ] Idle connections declaring a large frame are closed by a read timeout without allocating the full frame up front.
- [ ] Inbound connection count is capped (configurable) and excess connections are rejected promptly.
- [ ] Any handshake failure, including `ProtocolException`, closes the socket without an uncaught thread exception.
- [ ] Regression tests cover idle large frames, connection cap, and malformed first frame.
- [ ] Full suite passes.

## Fix

`readFrame` grows the payload buffer only as bytes arrive (initial 4 KiB), so a declared 16 MiB frame with no payload costs kilobytes instead of megabytes. Post-handshake sockets have a 30 s read timeout, inbound connections are capped by `TcpTransport.maxInboundConnections` (default 1024), and every handshake failure, including `RuntimeException`, closes the socket and decrements the counter.

Tests: `TcpTransportTest.capsInboundConnections`, `aMalformedHandshakeClosesOnlyThatSocket`. Verification: `.\mvnw.cmd test` (62 tests, 0 failures).
