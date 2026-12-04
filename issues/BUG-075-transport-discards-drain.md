---
id: BUG-075
title: "TcpTransport discards the drain result and never drains"
loop: production-readiness
category: bug
severity: high
status: fixed
tier: 1
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:328", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:208"]
owner_action: false
created: 2026-12-01
---

## Description

`TcpTransport.close()` calls `stop(Duration.ofMillis(250))`, ignores the `DrainResult`, and closes
its own sessions only afterwards. Because the reader loop now runs on the library's connection
thread, a live peer is always still draining when the grace expires, so every shutdown cuts every
session with `DRAIN_TIMEOUT`. The event bridge implements only `acceptFailed` and
`rejectedOverLimit`; `draining`, `drained`, `closed`, `suspended`, `resumed`, and `listenerBound`
stay at the no-op default.

## Why It Matters

Every normal restart becomes a forced cut of live peers, and the only layer that knows it was forced
throws the fact away. A `TRANSFER`, `STATE_SYNC`, or `MAILBOX_PUSH` in flight is aborted after
250 ms with no log line. Design §6 says `drained(cut)` is "observable and logged by the VM"; it is
neither.

## Detection / Reproduction

`TcpTransport.java:328` discards the return value; `:208-225` bridges two of nine events. Start two
nodes, connect, call `shutdown()`: the socket layer reports `finished=false, cut=1, stuck=0` and
nothing logs it.

## Expected

`close()` reacts to `draining` by closing sessions, so a clean shutdown reports `finished=true`, and
any cut is logged with its count.

## Actual

Always a silent forced cut; `DrainResult` dropped.

## Acceptance Criteria

- [x] `inboundEvents()` implements `draining`, `drained`, and `closed`.
- [x] `close()` closes sessions on `draining` and logs a non-empty cut.
- [x] Test: one connected peer, `close()`, assert `finished=true` and no `DRAIN_TIMEOUT`.
- [x] Full suite green.

## Fix

`inboundEvents()` now implements `draining` (closes every session so blocked readers return),
`drained` (logs a non-empty cut or stuck threads), and `closed` (logs a `DRAIN_TIMEOUT` cut).
`close()` keeps the `DrainResult` (`lastDrain()`) instead of discarding it.

Test: `TcpTransportTest.closeDrainsAConnectedPeerWithoutCuttingIt`.

Verification: `.\mvnw.cmd -B test` -> 359 tests, 0 failures.