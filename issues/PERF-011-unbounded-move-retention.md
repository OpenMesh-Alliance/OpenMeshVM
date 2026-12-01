---
id: PERF-011
title: "Bound in-flight moves and pushes that retain drained snapshots"
category: debt
severity: medium
status: fixed
labels: [migration, memory, bounds]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:77"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:502"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1271"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1801"
created: 2026-12-01
---

## Description

The `moves` and `pendingPushes` maps have no node-wide bound. Each in-flight move retains a drained `ActorCell.Snapshot` with state and mailbox, up to `maxMailboxBytes` per actor, until the call deadline. A burst against an unresponsive target can pin many snapshots at once.

## Expected

Moves and pushes use a configurable count/byte cap, like flush waiters and pending tells; excess moves fail before freezing.

## Actual

Retention scales with the number of actors and mailbox size, with no configured ceiling.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:77` — unbounded move/push maps.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:502` — registration has no cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1271` — pending push retains the late mailbox.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1801` — move context retains the snapshot.

## Acceptance Criteria

- [x] A configurable bound rejects excess in-flight moves before freeze/drain.
- [x] A stalled-target probe shows retained snapshots and bytes at or below the cap.

## Fix

Added `Builder.maxMoves` (default 10,000). `initiateMove` rejects a move when the map is full before freezing or draining the actor.

Test: `MoveLimitTest.excessInFlightMovesFailBeforeFreezingTheActor`. Verification: `.\mvnw.cmd test` (111 tests, 0 failures).
