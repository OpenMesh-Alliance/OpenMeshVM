---
id: DEBT-042
title: "The Transport handshake seam and handshakeTimeout are dead"
loop: production-readiness
category: debt
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:121", "src/main/java/org/openmesh/vm/socket/Transport.java:22", "src/main/java/org/openmesh/vm/socket/SocketServerConfig.java:72"]
owner_action: false
created: 2026-12-01
---

## Description

`Transport.handshake(Socket)` has no caller, `SocketServerConfig.handshakeTimeout()` has no reader,
and `CloseReason` has no `HANDSHAKE_TIMEOUT` value, although design §7.6 promises all three. A TLS
transport written against the documented seam would return unnegotiated sockets and hang with no
timeout.

## Why It Matters

This is a three-part public contract with no implementation. The first transport that needs
negotiation would silently fall back to plaintext instead of failing.

## Detection / Reproduction

`grep -rn handshakeTimeout src/main` matches only config; `Transport.handshake` has no call site.

## Expected

Either the seam is invoked under the timeout, or the option and the promise are removed.

## Actual

Declared, validated, never used.

## Acceptance Criteria

- [x] `startConnection` invokes `transport.handshake` under `handshakeTimeout`, closing with a distinct reason; or the seam and option are removed.
- [x] A test proves the invocation or the removal is consistent.
- [x] Full suite green.

## Fix

`serve` calls `transport.handshake(socket)` with `SO_TIMEOUT` taken from `handshakeTimeout` before it
builds the `Connection`; a handshake failure closes the socket and reports the new
`CloseReason.HANDSHAKE_TIMEOUT` without invoking the handler (a socket that cannot even
take the handshake timeout is closed with `IO_ERROR`). With a zero read timeout the socket is
explicitly reset to no timeout after negotiation.

Tests: `HandshakeSeamTest.theTransportHandshakeIsInvokedBeforeTheHandler`,
`HandshakeSeamTest.aHandshakeThatOutlivesTheTimeoutIsClosedWithItsOwnReason`.

Verification: `.\mvnw.cmd -B test` -> 381 tests, 0 failures.