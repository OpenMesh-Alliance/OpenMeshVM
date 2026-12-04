---
id: DEBT-043
title: "Public Transport seam cannot be injected"
loop: production-readiness
category: debt
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:48", "src/main/java/org/openmesh/vm/socket/Transport.java:29"]
owner_action: false
created: 2026-12-01
---

## Description

`Transport` is public with a documented TLS extension story, but `SocketServer.start(config, handler)`
hardcodes `new TcpListenerTransport()`. There is no injection overload, and `Transport.peername` has
no callers while `Connection` and `SocketServer` each cast `getRemoteSocketAddress()` themselves.

## Why It Matters

The promised seam cannot be installed without editing the library, and the public interface teaches a
contract the library does not honour. This is the second consumer's first surprise.

## Detection / Reproduction

`SocketServer.java:48`; `grep -rn "peername" src/main` shows the declaration only.

## Expected

Injectable transport (with a fake-transport test), or `Transport` package-private and the TLS promise
removed.

## Actual

Public but unreachable.

## Acceptance Criteria

- [x] Either an injection overload exists with a fake-transport test, or the interface is not public.
- [x] `peername` is used or removed.
- [x] Full suite green.

## Fix

`SocketServer.start(config, handler, transport)` injects a `Transport`; the two-argument overload
still uses `TcpListenerTransport`. The unused `Transport.peername` was removed (the library derives
the peer from the socket itself), so the interface now matches what it delivers.

Test: `TransportInjectionTest.anInjectedTransportOwnsTheListener`.

Verification: `.\mvnw.cmd -B test` -> 379 tests, 0 failures.