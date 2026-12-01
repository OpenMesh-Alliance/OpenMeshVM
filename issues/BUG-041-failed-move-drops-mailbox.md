---
id: BUG-041
title: "Preserve accepted messages when a failed move restores a full mailbox"
category: bug
severity: medium
status: fixed
labels: [migration, mailbox, data-loss, backpressure]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:360"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:531"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:522"
created: 2026-12-01
---

## Description

`restoreMailbox` drops messages that no longer fit and only logs a warning. A failed move restores the drained snapshot, but messages that arrived during the freeze can occupy the bound first, so previously accepted messages are discarded without telling their senders.

## Reproduction

`RestoreMailboxProbe2` with `maxMailboxSize(1)` accepts deltas 1, 2, and 4 around a failed move. After the failure the state is 5 and the log reports `restoring mailbox for slow-1 dropped 1 messages beyond the configured bound`; delta 2 was accepted before the move and is lost.

## Expected

A failed move preserves every message accepted before the freeze, or the loss at the bound is explicitly documented and reported to the sender.

## Actual

Accepted messages are silently dropped during restore.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:360` — `restoreMailbox` drops overflow.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:531` — `failMove` restores the snapshot.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:522` — the send-failure path restores it too.

## Acceptance Criteria

- [x] A failed move preserves messages accepted before the freeze.
- [x] A regression test fills the mailbox, fails a move, and checks every accepted message.

## Fix

`restoreMailbox` now restores the pre-freeze snapshot messages first and only then adds messages that arrived during the freeze. If the configured bound is exceeded, the late messages are shed; a message accepted before the move can no longer be displaced by one that raced the freeze.

Test: `FailedMoveMailboxTest.aFailedMovePreservesMessagesAcceptedBeforeTheFreeze`. Verification: `.\mvnw.cmd test` (102 tests, 0 failures).
