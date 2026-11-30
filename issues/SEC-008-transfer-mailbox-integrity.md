---
id: SEC-008
title: "Keep transfer, restore, replica-mailbox, and reply correlation within bounds"
category: bug
severity: medium
status: fixed
labels: [migration, mailbox, integrity, limits]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1040"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:326"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:872"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1168"
created: 2026-11-30
---

## Description

Four integrity gaps remained: `TRANSFER` ignored rejected mailbox offers but still acked; `restoreMailbox` re-added a drained snapshot without re-checking the caps; inbound replica mailboxes were checked by bytes only, not message count; and a wrong-peer reply removed the pending request before checking its sender, cancelling legitimate RPCs.

## Reproduction

- Transfer 49 messages to a target with a 5-message budget: move succeeds, target keeps ~5.
- Restore a drained 5-message mailbox on top of 5 freeze-time arrivals: 10 messages, twice the bound.
- Send a 2,000-message zero-length replica mailbox with `maxMailboxSize(5)`: all retained.
- Spoof a `QueryReply` from the wrong member with a predictable request id: the real reply is dropped.

## Expected

A transfer that cannot enqueue every message is rejected without ack; restore drops overflow with a warning; replica mailboxes respect count and bytes; a wrong-peer reply neither completes nor cancels the request.

## Actual

All four violated the stated bound/correlation.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1040` — offers ignored.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:326` — restore without caps.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:872` — bytes-only replica check.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1168` — remove-before-sender-check.

## Acceptance Criteria

- [ ] Transfer offers into a frozen target cell and refuses to install/ack if any message is rejected.
- [ ] Restore enforces both mailbox bounds and logs drops.
- [ ] Replica mailboxes enforce count and bytes.
- [ ] Wrong-peer replies leave the pending request and its future intact.
- [ ] Full suite passes.

## Fix

`onTransfer` freezes the new cell, offers the whole mailbox, disposes and refuses the transfer if any offer fails, and only then installs/unfreezes/acks. `restoreMailbox` applies count and byte caps with a warning. `STATE_SYNC` rejects mailbox count over `maxMailboxSize`. `completeReply` checks the sender before removing the pending entry.

Verification: `.\mvnw.cmd test` (74 tests, 0 failures).
