---
id: BUG-084
title: "Connection construction failure can leak a reservation forever"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:144", "src/main/java/org/openmesh/vm/socket/Connection.java:32"]
owner_action: false
created: 2026-12-01
---

## Description

`serve` catches only `IOException` while building the `Connection`. `Connection` casts
`getRemoteSocketAddress()` to `InetSocketAddress`, which throws `ClassCastException` for a non-INET
address family. That escapes, so `registry.release()` never runs and the slot is lost.

## Why It Matters

A future transport (proxy, Unix socket) silently and permanently exhausts inbound capacity on the
first connection. Not reachable with the current TCP transport, hence low severity.

## Detection / Reproduction

`SocketServer.java:143-147`; `Connection.java:32`.

## Expected

Construction failure closes the socket and releases the reservation.

## Actual

The reservation leaks on a runtime exception.

## Acceptance Criteria

- [x] The construction phase catches `Throwable` and always releases and closes.
- [x] `Connection` rejects a non-INET peer address with `IOException` instead of a cast.
- [x] Full suite green.

## Fix

`Connection` rejects a non-`InetSocketAddress` peer with `IOException` instead of a cast, and `serve`'s
construction phase catches `Throwable`, always closes and releases, and rethrows `Error`.

Tests: `ConnectionConstructionFailureTest.aNonInternetPeerAddressIsRejectedAsIOException`,
`ConnectionConstructionFailureTest.aRefusedConstructionReleasesTheReservation`.

Verification: `.\mvnw.cmd -B test` -> 374 tests, 0 failures.