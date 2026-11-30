---
id: BUG-001
title: "Preserve acknowledged messages when a migration fails or finishes"
category: bug
severity: critical
status: fixed
labels: [data-loss, migration, delivery]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:325"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:341"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:610"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:385"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:254"
created: 2026-11-30
---

## Description

Migration drains the mailbox at freeze time, but every failure or completion path can drop those messages. A failed move only unfreezes the cell and discards the drained snapshot; a successful move ignores the result of the unacknowledged `MAILBOX_PUSH` and disposes the cell; local routing ignores `offer` returning false while the cell is closed. Messages that were already `TELL_ACK`ed can therefore disappear.

## Reproduction

1. Send 500 tells to an actor while its behavior processes slowly.
2. Immediately call `move` to an unreachable peer and catch the failure.
3. Read the actor state/version: the drained mailbox is gone.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-repro\src\org\openmesh\vm\runtime\ReproFailedMoveBurst.java`.

## Expected

A failed move leaves every message on the owner (or restores the drained mailbox). A completed move delivers the frozen-time mailbox before the old cell is discarded, with an ack/retry path. A local tell that hits a closing cell is forwarded or retried, never dropped.

## Actual

Observed from the harness:

```
attempt 0: sent=500 processed=401 missing=99 mailbox=0
attempt 1: sent=500 processed=34  missing=466 mailbox=0
attempt 2: sent=500 processed=485 missing=15 mailbox=0
attempt 3: sent=500 processed=261 missing=239 mailbox=0
attempt 4: sent=500 processed=247 missing=253 mailbox=0
REPRODUCED: failed moves discarded 1072 messages
```

The successful path has the same hole: `send(context.targetNode, new MailboxPush(...))` at `OpenMeshNode.java:610` ignores the boolean result, then the cell is disposed at `:613`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:325` — freezes and drains the mailbox.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:332` — unreachable target only unfreezes; the snapshot is dropped.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:341` — `failMove` also only unfreezes.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:610` — `MAILBOX_PUSH` has no ack and its send result is ignored.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:385` — local `tell` ignores `cell.offer(...) == false`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:254` — `freezeAndDrain` clears the mailbox.
- `docs/specs/SPEC-openmesh-vm.md:69` — documents at-least-once delivery.

## Acceptance Criteria

- [ ] After a move to an unreachable or timed-out target, all enqueued messages are still processed on the owner.
- [ ] A completed move acknowledges `MAILBOX_PUSH` before the source discards the cell, or retries until delivered.
- [ ] A concurrent move + local tell test processes every sent message.
- [ ] Full suite passes, including the process-level failover test.

## Fix

A failed move now restores the drained mailbox in front of messages that arrived during the freeze and unfreezes the cell (`ActorCell.restoreMailbox`, `failMove`, send-failure path). A successful move sends late messages with an epoch-tagged `MAILBOX_PUSH`; the target acknowledges with `MAILBOX_PUSH_ACK` after enqueueing, the source retries until acknowledgement, and only then completes the move. Local tells that hit a closing/stale cell are kept in the pending-tell retry loop instead of being dropped.

Tests: `MigrationLossTest.failedMovePreservesTheDrainedMailbox`, updated `CodecTest` for the new ack. Verification: `.\mvnw.cmd test` (35 tests, 0 failures).
