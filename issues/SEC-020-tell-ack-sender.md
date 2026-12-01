---
id: SEC-020
title: "Accept a tell acknowledgement only from the peer the tell was sent to"
category: bug
severity: medium
status: fixed
labels: [security, delivery, retries, spoofing]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1044"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1235"
created: 2026-12-01
---

## Description

`onTellAck` removes a pending tell keyed only by `(actor, messageId)` and ignores the session that sent the ack. Any configured member that learns or predicts a pending id can cancel another node's retry, so a tell the sender believes was accepted is never delivered.

## Reproduction

Node `a` has a pending tell to `b`. Member `evil` sends `TELL_ACK(actor, messageId)`; `health().pendingTells` drops from 1 to 0 even though `b` never acknowledged. The other ack handlers (`STATE_ACK`, `TRANSFER_ACK`, `MAILBOX_PUSH_ACK`, replies) already correlate the sender.

## Expected

`TELL_ACK` is accepted only from the peer to which that tell is currently addressed.

## Actual

Any member's ack cancels the pending retry.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1044` — dispatch drops `from` for `TellAck`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1235` — removal has no sender check.

## Acceptance Criteria

- [x] `PendingTell` records the current target and `TELL_ACK` must match it.
- [x] A regression sends an ack from a third member and asserts the pending tell remains.
- [x] The project's build and test suite pass.

## Fix

## Fix

`PendingTell` records the peer the tell is currently addressed to (updated on every retry); `onTellAck` accepts an acknowledgement only from that peer. `TellAckSenderTest` routes a tell to a fake owner, injects an `TELL_ACK` from a third member, asserts the pending tell stays, then lets the real owner ack and asserts it completes.

Verification: `.\mvnw.cmd test`.
