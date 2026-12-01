---
id: BUG-036
title: "Keep a flushed replica mailbox until a newer full snapshot replaces it"
category: bug
severity: high
status: fixed
labels: [durability, replication, mailbox, failover]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1086"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1100"
  - "docs/specs/SPEC-openmesh-vm.md:54"
  - "docs/specs/SPEC-openmesh-vm.md:137"
  - "README.md:93"
created: 2026-12-01
---

## Description

A state-only `STATE_SYNC` stores `List.of()` as the replica mailbox. Any tick after a successful flush therefore erases the mailbox that flush made durable, so failover loses messages the caller believed were covered by the barrier. The wire spec says a state-only sync keeps the existing mailbox.

## Reproduction

`StateSyncMailboxProbe` installs a full snapshot with one pending delta-10 message, then a state-only sync at version 2:

```
after full sync: replicaMailbox=1 replicaVersion=1
after state-only sync: replicaMailbox=0 replicaVersion=2
after promotion: value=5 (state said 5, queued message adds 10)
```

## Expected

A message included in a successful `flush` remains on the replica until either it is processed on the owner and a consistent newer snapshot replaces it, or it is promoted.

## Actual

The next state-only tick drops it.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1086` — state-only sync forces an empty mailbox.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1100` — the empty list is stored in `ReplicaData`.
- `docs/specs/SPEC-openmesh-vm.md:54` — `flush` is the state+mailbox barrier.
- `docs/specs/SPEC-openmesh-vm.md:137` — state-only sync keeps the replica mailbox.
- `README.md:93` — the barrier is state+mailbox at that point.

## Acceptance Criteria

- [x] A full mailbox snapshot survives later state-only ticks, or the implementation uses an explicit safe watermark/delta that cannot lose unprocessed messages.
- [x] A full-sync -> state-only -> promotion test preserves the queued message.
- [x] The spec, README, and implementation agree on the chosen semantics.

## Fix

Continuous replication no longer sends a state-only snapshot while the mailbox is non-empty; it waits until the mailbox drains and then ships the new state with an empty mailbox. The replica keeps its existing mailbox for state-only frames and ignores one whose mailbox version does not match the stored snapshot, so state and mailbox cannot drift apart.

Test: `StateOnlyMailboxTest.stateOnlySyncCannotEraseAFlushedMailbox`. Verification: `.\mvnw.cmd test` (95 tests, 0 failures).
