---
id: DEBT-010
title: "Align the at-least-once and flush documentation with the mailbox behavior"
category: debt
severity: medium
status: fixed
labels: [documentation, delivery, durability]
files:
  - "docs/specs/SPEC-openmesh-vm.md:69"
  - "README.md:93"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:724"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:651"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:474"
created: 2026-11-30
---

## Description

The spec promises at-least-once delivery to the mailbox across node failures, while the README says `flush` is not a mailbox barrier. A remote tell is acknowledged after enqueue, removed from the sender on ack, and the mailbox is replicated asynchronously; `flush` can return without sending an unsynced mailbox when the state version is already acked. A caller cannot tell whether an acked message survives a crash.

## Reproduction

Fill a mailbox, flush while the state version is already acked, kill the owner before the next mailbox sync; the acked messages are gone.

## Expected

One documented, truthful guarantee: either mailbox sync is part of `flush` (or a separate barrier), or the docs state best-effort-until-next-sync and that `flush` covers state only.

## Actual

Two documents imply different guarantees.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:69` — at-least-once mailbox promise.
- `README.md:93` — flush is not a mailbox barrier.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:724` — ack after enqueue.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:651` — sender drops on ack.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:474` — flush can return with unsynced mailbox.

## Acceptance Criteria

- [ ] Spec and README state the same delivery/flush contract.
- [ ] If flush remains state-only, a separate mailbox barrier or the loss window is documented.
- [ ] A test pins the chosen behavior.
- [ ] Full suite passes.

## Fix

The spec and README now state the same contract: retries are at-least-once while an owner is reachable; a message acknowledged by an owner that dies before its mailbox reaches a replica can be lost; `flush` is a state barrier and does not drain or sync the mailbox. The misleading “as the CLI demo does” polling claim was removed.

Verification: `.\mvnw.cmd test` (73 tests, 0 failures).
