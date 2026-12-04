---
id: BUG-045
title: "Do not wedge an actor when its move target dies during freeze"
category: bug
severity: critical
status: fixed
labels: [migration, failover, race, liveness]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:522"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:533"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:560"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1655"
created: 2026-12-01
---

## Description

`initiateMove` publishes the `MoveContext` into `moves` before `freezeAndDrain` completes and
before `context.snapshot` is assigned. If the target is declared dead in that window,
`failMovesTo` calls `failMove`, which dereferences the still-null snapshot. The NPE aborts the
repair task before `promoteReplicas`, `removePlacementsWithoutReplica`, and `handleReplicaDeath`
run, and the source cell stays frozen with no timeout left to recover it.

## Reproduction

1. Start two nodes, create a slow actor on A.
2. Start a move to B while the actor is busy in `freezeAndDrain`.
3. Kill/close B so A marks it dead during the freeze.
4. Observe `NullPointerException` at `failMove`, `repair after losing b failed`, a move timeout,
   and a frozen actor that ignores later tells.

## Expected

A move whose target dies during the freeze fails cleanly: the mailbox is restored, the cell is
unfrozen, and the peer-death repair still runs. The actor remains usable.

## Actual

The repair chain aborts on a null snapshot; the actor stays frozen.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:522` — context published before snapshot.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:533` — snapshot assigned later.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:560` — `failMove` dereferences it.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1655` — repair task wrapped in one try.
- Repro: `MoveTargetDeathDuringFreezeRepro` reproduces in 5 of 8 runs.

## Acceptance Criteria

- [ ] A target death during `freezeAndDrain` restores the mailbox and unfreezes the cell.
- [ ] The peer-death repair still runs after the failed move (or is retried).
- [ ] A regression test covers the freeze-window death and a subsequent tell.
- [ ] The project's build and test suite pass.

## Fix

`failMove` now records the failure and defers cell cleanup while `context.snapshot` is null, so
`initiateMove` can finish `freezeAndDrain` and then restore the mailbox/unfreeze. `initiateMove`
also re-checks `dead.contains(targetNode)` and the context state after the freeze; `failMovesTo`
catches per-move failures so promotion and replica repair still run. Added
`MoveTargetDeathDuringFreezeTest`.

Verification: `.\mvnw.cmd test` → 117 tests, 0 failures.
