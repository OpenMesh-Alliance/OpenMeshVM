---
id: SEC-014
title: "Bound placement epochs and use checked increment arithmetic"
category: bug
severity: medium
status: fixed
labels: [security, directory, epoch, overflow, routing]
files:
  - "src/main/java/org/openmesh/vm/runtime/Placement.java:18"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:501"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1524"
created: 2026-12-01
---

## Description

Any positive `long` epoch is accepted, and moves/promotion add one without a checked bound. A member can publish `Long.MAX_VALUE`, permanently outrank legitimate placements on a node and make subsequent increments overflow.

## Reproduction

`EpochPoison` sends `Placement(actor,"a",Long.MAX_VALUE,...)`, then a normal move:

```
after forged placement epoch=9223372036854775807
move reported success
a directory after move=a@9223372036854775807
b directory after move=b@2
a query failed: actor is not on this node: victim
```

## Expected

Epochs above a documented safe maximum are rejected, increments use checked arithmetic, and overflow fails the operation without changing ownership.

## Actual

One forged placement strands routing until restart.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/Placement.java:18` — accepts any positive long.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:980` — applies any higher placement.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:501` — unchecked `epoch + 1` for moves.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1524` — unchecked promotion increment.

## Acceptance Criteria

- [x] A `Long.MAX_VALUE` placement cannot prevent a later legitimate move.
- [x] An increment at the safe maximum fails cleanly without changing ownership.
- [x] A regression test covers both.

## Fix

Placement, state-sync, and transfer epochs must be positive and no higher than `Long.MAX_VALUE - 1_000_000`. Moves refuse to increment at the limit, so `Long.MAX_VALUE` cannot enter the directory and later arithmetic cannot overflow silently.

Test: `EpochBoundTest.aMaximumEpochPlacementCannotPoisonLaterMoves`. Verification: `.\mvnw.cmd test` (100 tests, 0 failures).
