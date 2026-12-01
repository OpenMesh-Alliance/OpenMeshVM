---
id: BUG-034
title: "Complete flush only on the ack for its own state-plus-mailbox snapshot"
category: bug
severity: high
status: fixed
labels: [durability, flush, ack-correlation]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1126"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1153"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:547"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:561"
  - "src/main/java/org/openmesh/vm/transport/WireMessage.java:34"
created: 2026-12-01
---

## Description

A flush waiter records only the state version. `STATE_ACK` carries only actor/version, and `onStateAck` completes every waiter with `version <= ack.version`. An ack for the initial snapshot or a later state-only snapshot can therefore complete a flush whose state+mailbox frame was never acknowledged.

## Reproduction

`FlushAckRace` (temp `spec-audit`) acks state-only syncs but withholds the full snapshot ack:

```
deliberately not acking full snapshot v=4 mailbox=0 mailboxVersion=8
flush result=4
full snapshot unacked=true
health=... unsyncedMailboxes=1 ... pendingFlushes=0
```

`FlushFalseAckRepro` shows the same with the initial snapshot.

## Expected

`flush` returns only after the replica acknowledges the specific state+mailbox snapshot that flush sent.

## Actual

An unrelated state-only or earlier ack completes the barrier.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:547` — waiter captures only the version.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:561` — the waiter has no snapshot identity.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1126` — `onStateAck` matches only by version.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1153` — all waiters at or below the version complete.
- `src/main/java/org/openmesh/vm/transport/WireMessage.java:34` — `StateAck` carries no mailbox or snapshot identity.

## Acceptance Criteria

- [x] A flush does not complete on the initial sync, a state-only sync, or an older snapshot ack.
- [x] A raw-replica test that withholds the full-snapshot ack makes `flush` time out.
- [x] A matching full-snapshot ack still completes the flush.

## Fix

Every `STATE_SYNC` now carries a per-actor `snapshotId`, echoed by `STATE_ACK`. A flush waiter records the id of its state+mailbox snapshot and completes only on that ack; mailbox-synced bookkeeping likewise requires the id of the latest full snapshot. A state-only or earlier ack can no longer satisfy the barrier.

Test: `FlushSnapshotAckTest.aStateOnlyAckCannotCompleteAFlushWithAnUnackedFullSnapshot`. Verification: `.\mvnw.cmd test` (93 tests, 0 failures).
