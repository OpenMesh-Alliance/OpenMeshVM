---
id: BUG-049
title: "Honour caller flush timeouts longer than callTimeout"
category: bug
severity: medium
status: fixed
labels: [flush, timeout, api]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1826"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:574"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1482"
created: 2026-12-01
---

## Description

Every flush waiter timer uses the node-wide `callTimeout`, ignoring a larger caller timeout. `flush(actor, 10s)` with `callTimeout=5s` fails at 5 s. This is the same class BUG-012 fixed for moves.

## Reproduction

`FlushTimeoutProbe`: `flush(timeout=10s)` fails after 5,004 ms with `IllegalStateException`; `PromotionOrderTest` with a 10 s flush also fails at ~5.5 s under load.

## Expected

The internal waiter deadline follows the caller's explicit timeout.

## Actual

The waiter expires at `callTimeout` first.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1826` — waiter timer uses `callTimeout`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:574` — caller waits independently.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1482` — remote path same cap.

## Acceptance Criteria

- [x] `flush(actor, t)` does not fail before `t`.
- [x] Remote flush carries or documents the effective deadline.
- [x] A regression test covers `t > callTimeout`.

## Fix

`addFlushWaiter` takes the effective deadline: the caller's explicit timeout on the local path, the node's `callTimeout` for a remote `FLUSH` (which carries no deadline). The `flush` Javadoc and SPEC §2.3 document the difference. `FlushTimeoutTest` now uses a scripted replica that acknowledges the initial snapshot and then stops, so both the short-timeout and long-timeout paths are real.

Tests: `FlushTimeoutTest.flushFailsWithinTheTimeoutWhenTheReplicaNeverAcks`, `FlushTimeoutTest.aCallerTimeoutLongerThanCallTimeoutIsHonoured`. Verification: `.\mvnw.cmd test`.
