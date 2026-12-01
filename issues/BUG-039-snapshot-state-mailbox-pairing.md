---
id: BUG-039
title: "Snapshot state and mailbox from one linearization point"
category: bug
severity: high
status: fixed
labels: [replication, migration, atomicity, data-loss]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:438"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:441"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:447"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:264"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:739"
created: 2026-12-01
---

## Description

`snapshot()` copies state under `stateLock`, releases it, then copies the mailbox under `mailboxLock`. Processing can poll a message under the mailbox lock and apply it under the state lock between those copies. The message is then reflected in neither the returned state nor the returned mailbox.

## Reproduction

`SnapshotPairingRepro` queues 20 messages, coordinates `process` between the two copies, and prints:

```
INCONSISTENT attempt=0 version=0 mailbox=0 total=20 (message 1 queued at state copy, missing)
```

## Expected

Every message not reflected in the returned state version is present in the returned mailbox.

## Actual

A message can disappear from both halves of a replication or flush snapshot.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:438` — `snapshot` entry.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:441` — state copied under `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:447` — mailbox copied later under `mailboxLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:264` — processing polls and applies across those locks.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:739` — flush/replication consume the snapshot.

## Acceptance Criteria

- [x] A snapshot is atomic with respect to message processing: no accepted message is absent from both state and mailbox.
- [x] A regression test coordinates processing between copies and verifies the message survives flush + failover.

## Fix

Processing and snapshotting share a `snapshotLock`; a snapshot holds it while copying state and mailbox, and processing holds it across poll, behavior, and state update. A message is therefore always in exactly one half of the snapshot.

Test: `SnapshotPairingTest.aSnapshotNeverDropsAMessageBetweenStateAndMailbox`. Verification: `.\mvnw.cmd test` (98 tests, 0 failures).
