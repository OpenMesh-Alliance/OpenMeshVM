---
id: BUG-033
title: "Keep the source actor when the move target dies before the late-mailbox ack"
category: bug
severity: critical
status: fixed
labels: [migration, data-loss, target-death]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1251"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1263"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:667"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1280"
  - "docs/specs/SPEC-openmesh-vm.md:65"
created: 2026-12-01
---

## Description

After `TRANSFER_ACK`, the source removes the move context and closes/drains its cell to build a `MAILBOX_PUSH`. If the target then dies before acknowledging that push, the timeout path calls `finishMove`, which disposes the source and announces the dead target. The move reports failure while no live copy remains.

## Reproduction

Run `MoveTargetDeathLossRepro` from `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-audit` against `target/classes`:

```
target acked TRANSFER epoch=2
target got MAILBOX_PUSH with 5 messages; dying without ack
move failed: move volatile-1 failed
localCells=0 placement=Optional[Placement[actor=volatile-1, nodeId=b, epoch=2, ...]]
queryAfterFailure=IllegalStateException: query volatile-1 timed out
```

## Expected

A move that fails before the target confirms the late mailbox leaves a queryable, processing copy on the source, as SPEC 2.4 promises.

## Actual

The source is disposed, the placement points at the dead target, and the actor has zero live copies.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1251` — `onTransferAck` starts the push phase.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1263` — the context is removed before the push is confirmed.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:667` — push timeout calls `finishMove`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1280` — `finishMove` disposes the source and applies the target placement.
- `docs/specs/SPEC-openmesh-vm.md:65` — failed migration must leave the actor on the owner.

## Acceptance Criteria

- [x] A target that acks `TRANSFER` and then dies before `MAILBOX_PUSH_ACK` leaves the source actor queryable and processing.
- [x] The failed move does not publish the dead target as the owner.
- [x] A regression test covers this sequence and the full suite passes.

## Fix

The source cell stays frozen but open after `TRANSFER_ACK`; the move context remains registered, and late messages are pushed from a mailbox view without closing the source. A new mailbox version triggers another push. `markDead` fails all moves to the dead target, and `failMove` restores the original snapshot mailbox in front of the late messages and unfreezes the source. A push timeout now fails the move instead of calling `finishMove`.

Test: `MoveTargetDeathTest.aTargetDyingBeforeTheLateMailboxAckLeavesTheSourceServing`. Verification: `.\mvnw.cmd test` (90 tests, 0 failures).

## Regression (2026-12-01, round 2)

The target can now die *during the freeze*, before `MoveContext.snapshot` is set. `failMove` removed the context and then dereferenced the null snapshot, throwing `NullPointerException` out of `failMovesTo`. The `markDead` repair task caught it around all four steps, so promotion, placement cleanup, and replica-death handling were skipped; the context was already gone, so the move never unwound and the actor stayed frozen with its drained mailbox lost.

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:595` - `context.snapshot.mailbox()` with a null snapshot.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1761` - one `try` around all repair steps.

Repro: `MoveTargetDeathDuringFreezeTest` (blocked actor, move to `b`, `b` dies while freezing): `repair after losing b failed: NullPointerException ... context.snapshot is null`, the actor never processes again, and `b`'s durable actor is not promoted.

Acceptance: a death during the freeze fails the move cleanly (mailbox restored, actor processing), and each repair step runs independently so promotion still happens.

## Fix (2026-12-01, round 2)

`failMove` records the reason instead of touching the cell when the snapshot is not ready; `initiateMove` owns the unwind after the freeze (and also re-checks `dead.contains(target)`) so the mailbox is restored exactly once and the actor is unfrozen. `markDead` runs each repair step through `repairAfterLoss`, so a failing move cleanup can no longer skip replica promotion.

Test: `MoveTargetDeathDuringFreezeTest.aTargetDyingDuringTheFreezeLeavesTheSourceServing`.

