---
id: BUG-020
title: "Do not acknowledge a replica sync that was discarded"
category: bug
severity: high
status: fixed
labels: [durability, flush, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:811"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:817"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:825"
  - "docs/specs/SPEC-openmesh-vm.md:55"
created: 2026-11-30
---

## Description

When a replica discards a `STATE_SYNC` because its directory names a different owner/epoch, it still sends `STATE_ACK`. The owner accepts that ack from the current replica, marks the version acknowledged, and completes `flush` even though no replica stored the state.

## Reproduction

Node `b` has peers `a`,`c`; receive `PLACEMENT(actor, c, epoch 2)` from `c`; node `a` owns the actor at epoch 1 with replica `b`; `a.tell` + `a.flush`. Observed: `discarding sync ... current owner is c`, but `a.flush()` returned 1 while `b.heldReplicas=0`. Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-spec-r2\Repro.java`.

## Expected

A replica acks only after storing the version (or when it already holds at least that version for the same owner). A discarded sync is not acknowledged, so `flush` fails/times out instead of reporting false durability.

## Actual

The discarded path falls through to `send(StateAck)`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:811` — discard branch.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:817` — unconditional ack.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:825` — owner trusts the ack.
- `docs/specs/SPEC-openmesh-vm.md:55` — flush means the replica acknowledged the version.

## Acceptance Criteria

- [ ] A discarded sync produces no `STATE_ACK`; `flush` does not succeed unless a replica holds the version.
- [ ] A test with a conflicting placement asserts no ack and no replica entry.
- [ ] Full suite passes.

## Fix

`onStateSync` acknowledges only when it stored the snapshot or already holds at least that version for the same owner. A sync rejected because the directory names another owner/epoch is logged and not acknowledged, so `flush` cannot complete on a snapshot the replica never stored.

Test: `DiscardedSyncAckTest.aDiscardedSyncIsNotAcknowledged`. Verification: `.\mvnw.cmd test` (63 tests, 0 failures).
