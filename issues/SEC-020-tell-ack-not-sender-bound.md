---
id: SEC-020
title: "Accept TELL_ACK only from the tell's current target"
category: bug
severity: medium
status: open
labels: [security, delivery, protocol]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1047"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1219"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2083"
created: 2026-12-01
---

## Description

`TELL_ACK` dispatch drops the session sender and removes a pending tell keyed only by
`(actor, messageId)`. `PendingTell` does not record the peer it was sent to, unlike every other
ack handler. Any configured member that learns or predicts a pending id can cancel the sender's
retry while the real owner never accepted the message.

## Reproduction

A pending tell to owner B; a configured member `evil` sends `TELL_ACK(actor, id)`; the pending
tell count drops to zero without B acknowledging.

## Expected

`PendingTell` records the current target; an ack from any other peer is ignored.

## Actual

Any member ack cancels the retry.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1047` — sender dropped.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1219` — key-only removal.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2083` — no target in `PendingTell`.

## Acceptance Criteria

- [ ] A third-member ack leaves the pending tell intact; the real target's ack completes it.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
