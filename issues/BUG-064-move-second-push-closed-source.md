---
id: BUG-064
title: "Keep the move source open until every push acknowledgement arrives"
category: bug
severity: critical
status: fixed
labels: [migration, data-loss, availability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1801"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1730"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:560"
created: 2026-12-01
---

## Description

After a target acknowledged the first late-mailbox push, the source called `closeAndDrain()`, which returned the same messages again (the view was a copy, not a drain) and queued a second push. The source cell was now closed. If that second push was lost or its target died, `failMove` ran but `restoreMailbox`/`unfreezeAndSchedule` returned immediately on the closed cell: the actor stopped processing, the directory still named the source, and the pre-freeze mailbox was lost.

## Fix

The source stays open until a push acknowledgement proves the mailbox is empty. `ActorCell.removeDelivered` removes exactly the acknowledged messages; a new push only carries messages that arrived in the meantime. `closeAndDrain` runs only when nothing remains, immediately before `finishMove`, under the move-context lock.

Tests: `FailedMoveAfterPushAckTest.aFailedSecondPushLeavesTheSourceActorProcessing`, `FailedMoveMailboxTest`.

Verification: `.\mvnw.cmd test`.

## Round-5 hardening (2026-12-01)

The source cell is also reopened by `restoreMailbox` if a push had already closed it, and `failMove` restores the messages held by the cancelled pending push, so every accepted message survives a failed move even on the close/drain race path.


## Round-5 follow-up (2026-12-01)

`failMove` only adds the cancelled push's messages when the cell was already closed by `closeAndDrain`; on an open cell they are still in the mailbox (`mailboxView` is a copy), so adding both duplicated every late message. `MoveTargetDeathTest` pins the total exactly.

