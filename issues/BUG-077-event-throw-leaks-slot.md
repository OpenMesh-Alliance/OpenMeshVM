---
id: BUG-077
title: "A throwing event listener permanently leaks an admission slot"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/SocketServer.java:169"]
owner_action: false
created: 2026-12-01
---

## Description

The `closed` event is emitted before `registry.remove`/`registry.release` and is not guarded, while
`onClose` two lines above is guarded. A listener that throws kills the connection thread with an
uncaught exception, so the slot and the live entry leak.

## Why It Matters

One bad listener in the VM's telemetry bridge silently caps inbound peers at `maxConnections`
forever, with no event and no log. Verified by repro (`ReproEventThrow.java`): two connections with
`maxConnections(1)` leave `activeConnections() == 1` and `stop` waits the full grace for a
connection it cannot close.

## Detection / Reproduction

`SocketServer.java:169`; repro `%TEMP%\opencode\repro\ReproEventThrow.java`.

## Expected

A throwing listener is contained like a throwing `onClose`; accounting always completes.

## Actual

Uncaught exception, leaked slot, `drained(finished=false, cut=0)`.

## Acceptance Criteria

- [x] The `closed` emit is guarded by the same `try/catch (RuntimeException)` as `onClose`.
- [x] Test: throwing listener, two sequential connections, `activeConnections() == 0`.
- [x] Full suite green.

## Fix

The `closed` emit is wrapped in `try/catch (RuntimeException)`, so a throwing telemetry listener no
longer aborts `serve` before `registry.remove`/`registry.release`.

Test: `EventThrowTest.aThrowingClosedListenerDoesNotLeakTheSlot`.

Verification: `.\mvnw.cmd -B test` -> 361 tests, 0 failures.