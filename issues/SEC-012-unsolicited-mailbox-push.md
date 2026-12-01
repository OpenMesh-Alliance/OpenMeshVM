---
id: SEC-012
title: "Accept MAILBOX_PUSH only from the previous owner of a matching transfer"
category: bug
severity: high
status: fixed
labels: [security, migration, message-injection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1298"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1300"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1304"
created: 2026-12-01
---

## Description

`onMailboxPush` checks only that the cell exists and its epoch matches. It does not require a preceding `TRANSFER` from the same sender, so any configured member can inject arbitrary application messages into any actor.

## Reproduction

`MailboxPushAuth` sends `MailboxPush(victim, epoch=1, delta=500)` from `evil` without a move:

```
before: value=0 epoch=1
after push at current epoch: value=500
```

## Expected

A push is accepted only from the source of a matching acknowledged transfer for the same actor and epoch; otherwise it is dropped without an ack.

## Actual

A forged push is enqueued and acknowledged.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1298` — sender is ignored except for the ack target.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1300` — only actor/epoch are checked.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1304` — every supplied message is offered.

## Acceptance Criteria

- [x] A push without a matching acknowledged transfer is dropped without an ack and does not change actor state.
- [x] The legitimate move late-mailbox path still delivers its messages.
- [x] A regression test covers the forged push.

## Fix

A successful `TRANSFER` records the installing source and epoch. `MAILBOX_PUSH` is accepted only when it comes from that source for the same actor epoch; local actor creation clears any stale record.

Test: `MailboxPushAuthorizationTest.aConfiguredMemberCannotInjectMessagesWithoutATransfer`. Verification: `.\mvnw.cmd test` (92 tests, 0 failures).
