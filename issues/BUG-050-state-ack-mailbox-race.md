---
id: BUG-050
title: "Correlate the mailbox version with the acknowledged snapshot atomically"
category: bug
severity: medium
status: fixed
labels: [replication, flush, race, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1246"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1248"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:204"
created: 2026-12-01
---

## Description

`onStateAck` checks `ack.snapshotId() == cell.lastMailboxSnapshotId()` and then reads
`cell.lastMailboxSnapshotMailboxVersion()` separately. A concurrent `markSyncSent` for a newer
full snapshot can change the second value between the check and the read, so an ack for the older
snapshot marks the newer mailbox as synced. A later `flush` can then report success without
shipping that mailbox.

## Reproduction

1. Start a full snapshot S1 and let its ack arrive.
2. Start a newer full snapshot S2 concurrently.
3. Interleave `markSyncSent(S2)` between the check and the version read.
4. Observe `hasUnsyncedMailbox()==false` while the replica only holds S1.

## Expected

The ack carries (or captures atomically) the snapshot id and its mailbox version, so an older ack
cannot mark a newer mailbox as synced.

## Actual

The snapshot id and mailbox version are read non-atomically.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1246` — id check.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1248` — separate version read.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:204` — concurrent `markSyncSent`.

## Acceptance Criteria

- [ ] An ack for an older snapshot never marks a newer mailbox as synced.
- [ ] A test with overlapping full snapshots shows the next `flush` still sends the mailbox.
- [ ] The project's build and test suite pass.

## Fix

`ActorCell.ackMailboxSnapshot(snapshotId, version)` atomically checks that the ack names the
current full snapshot and advances the synced mailbox watermark; `markSyncSent` now uses the same
monitor. The separate id/version reads in `onStateAck` are gone. Added
`FlushCoalescingTest.anOlderAckCannotMarkANewerMailboxSynced`.

Verification: `.\mvnw.cmd test` → 123 tests, 0 failures.
