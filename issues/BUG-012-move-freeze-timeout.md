---
id: BUG-012
title: "Bound the whole move, including the freeze, by the caller timeout"
category: bug
severity: high
status: fixed
labels: [migration, availability, timeout]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:310"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:438"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:441"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:255"
created: 2026-11-30
---

## Description

`initiateMove` calls `freezeAndDrain()` synchronously before scheduling the move timeout, and `freeze()` waits for the in-flight behavior without a deadline. A move with a 100 ms caller timeout can therefore block for the behavior's full duration, and if the caller times out first the cell remains frozen until the separate `callTimeout` fires. A target already marked dead is also not rejected before freezing.

## Reproduction

- A behavior blocked on a latch: `move(actor, "b", 100ms)` still runs after 1.5 s and fails only at ~1.6 s.
- A silent target: the call throws after ~102 ms, but a tell sent right after is not processed until ~1.4 s.
Harnesses: `MoveFreezeRepro.java`, `MoveTimeoutFreezeRepro.java` under `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-correct\`.

## Expected

The caller's timeout bounds the entire move including the freeze; on expiry the cell is unfrozen immediately. A dead/unknown target fails before any freeze.

## Actual

Freezing is unbounded; the fail move timer uses `callTimeout`, not the caller's timeout; dead targets freeze first.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:310` — caller timeout only waits on the future.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:438` — freeze happens before the timeout is scheduled.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:441` — timeout is hard-coded to `callTimeout`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:255` — `freeze()` waits without a deadline.

## Acceptance Criteria

- [ ] `move(actor, target, 100ms)` returns within a small tolerance even when the behavior is blocked, and the actor processes a subsequent tell immediately.
- [ ] A target already in `dead` fails before freezing.
- [ ] A timeout test asserts the cell is unfrozen and tells continue.
- [ ] Full suite passes.

## Fix

`ActorCell.freeze`/`freezeAndDrain` now take a deadline and unfreeze before throwing if the in-flight behavior does not finish. The caller's timeout is passed into `initiateMove`, used both for the freeze and for the fail-move timer; a target already in `dead` fails before freezing. `ActorCell.epoch` is volatile so reading it no longer waits on a busy actor's `stateLock`.

Test: `MoveTimeoutTest.theCallerTimeoutBoundsTheFreezeAndTheActorRecovers`. Verification: `.\mvnw.cmd test` (65 tests, 0 failures).
