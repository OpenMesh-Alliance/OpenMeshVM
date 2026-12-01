---
id: BUG-053
title: "Complete a flush whose reserved snapshot was acknowledged before the waiter registered"
category: bug
severity: medium
status: fixed
labels: [flush, race, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:571"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:576"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1480"
created: 2026-12-01
---

## Description

`flushLocal` reserves an in-flight snapshot with `reserveFlushSnapshot`, then registers a `FlushWaiter`. `onStateAck` runs on the per-peer inbound queue and can process the acknowledgement for that snapshot between the two steps. The waiter is then registered after the only event that could complete it and the call waits for its full timeout even though the state is already durable. `onFlushRequest` has the same gap for remote flushes.

## Reproduction

`FlushSnapshotAckTest.aStateOnlyAckCannotCompleteAFlushWithAnUnackedFullSnapshot` fails intermittently in a full run at its first `flush` (before any deliberate delay): `flush timed out for slow-1` after 5 s while the fake replica acknowledged every snapshot. The window is the gap between `reserveFlushSnapshot` and `addFlushWaiter`.

## Expected

A flush completes as soon as its target version and mailbox are acknowledged, whether the ack arrives before or after the waiter is registered.

## Actual

An ack that lands in the window is lost for the waiter and the flush times out.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:571` - reservation taken.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:576` - waiter registered afterwards.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1480` - remote path has the same gap.
- Full-suite failure: `target/surefire-reports/org.openmesh.vm.runtime.FlushSnapshotAckTest.txt`, `flush timed out for slow-1`.

## Acceptance Criteria

- [ ] A flush re-checks the acknowledged state after registering its waiter and completes immediately.
- [ ] A stress test creates and flushes many actors against an acking replica without a timeout.
- [ ] The project's build and test suite pass.

## Fix

Both flush paths re-check the acknowledged version after registering the waiter and complete immediately when the reserved snapshot was already acknowledged; `flushIsDurable` centralises the condition. A package-private hook (`setFlushWaiterHook`) lets the regression test place the acknowledgement inside the window.

Test: `FlushCompletionRaceTest.anAckThatArrivesBeforeTheWaiterStillCompletesTheFlush`. Verification: `.\mvnw.cmd test` (116 tests, 0 failures).
