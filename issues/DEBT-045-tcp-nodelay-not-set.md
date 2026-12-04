---
id: DEBT-045
title: "Library does not set TCP_NODELAY although the design says it does"
loop: production-readiness
category: debt
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/TcpListenerTransport.java:24", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:374"]
owner_action: false
created: 2026-12-01
---

## Description

Design §7.3 states "`TCP_NODELAY` is set after accept". `TcpListenerTransport.accept` returns the
socket untouched and `SocketServer` never sets it; the VM only works because `TcpTransport.handshake`
sets it itself.

## Why It Matters

A second consumer of the "stand-alone" layer silently gets Nagle delays, and the documented guarantee
is false. The VM compensates, so no test notices.

## Detection / Reproduction

`TcpListenerTransport.java:24-26`; `grep -rn "setTcpNoDelay" src/main` matches only `TcpTransport`.

## Expected

The library sets it (or the doc says the application owns it).

## Actual

Neither side of the doc is true for embedders.

## Acceptance Criteria

- [x] The library sets `TCP_NODELAY` after accept, or §7.3 is corrected.
- [x] A test asserts the option on an accepted connection.
- [x] Full suite green.

## Fix

`TcpListenerTransport.accept` sets `TCP_NODELAY` on every accepted socket (best effort), matching
design 7.3; `TcpTransport`'s own call remains as a second guard.

Test: `TcpNoDelayTest.acceptedConnectionsHaveNagleDisabled`.

Verification: `.\mvnw.cmd -B test` -> 377 tests, 0 failures.