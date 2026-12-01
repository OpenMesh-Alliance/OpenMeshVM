---
id: BUG-042
title: "Replay the replica mailbox before a promoted actor becomes visible"
category: bug
severity: medium
status: fixed
labels: [failover, ordering, promotion, mailbox]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1512"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1528"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1535"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:252"
created: 2026-12-01
---

## Description

Promotion publishes the cell and placement before replaying the replica mailbox. `offer` schedules processing immediately, so a local tell that arrives after the placement becomes visible can be processed before older recovered messages. `cells.put` also ignores its return value, so a concurrent local cell can be overwritten.

## Expected

Freeze the promoted cell, replay the whole mailbox, then publish/unfreeze it so recovered messages stay before new tells.

## Actual

The placement is visible and processing can start before replay completes.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1512` — promotion entry.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1528` — `cells.put` ignores the previous value.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1535` — mailbox replay happens after publication.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:252` — offers schedule processing immediately.

## Acceptance Criteria

- [x] A post-promotion tell cannot run before an older replayed mailbox message.
- [x] A concurrent local create cannot be silently overwritten.
- [x] A regression test coordinates placement visibility and processing order.

## Fix

Promotion now freezes the new cell, replays the entire replica mailbox, installs the cell with `putIfAbsent`, publishes the placement, and only then unfreezes. A local tell that arrives after the placement is appended behind every recovered message; a concurrent local create causes the promotion to abandon its cell instead of overwriting it.

Test: `PromotionOrderTest.aPostPromotionTellRunsAfterTheRecoveredMailbox`. Verification: `.\mvnw.cmd test` (103 tests, 0 failures).
