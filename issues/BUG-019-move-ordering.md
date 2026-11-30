---
id: BUG-019
title: "Follow the documented move ordering for late mailbox push"
category: bug
severity: medium
status: fixed
labels: [migration, ordering, at-least-once]
files:
  - "docs/specs/SPEC-openmesh-vm.md:62"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:874"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:885"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:555"
created: 2026-11-30
---

## Description

The spec orders a move as freeze -> `TRANSFER` -> `TRANSFER_ACK` -> `MAILBOX_PUSH` -> drop local actor -> announce placement. The code drops/disposes the source cell and broadcasts the new placement before sending the push. If the push times out, late messages are lost after the new owner is already visible; they can also be processed after post-move messages.

## Reproduction

Delay or drop `MAILBOX_PUSH` while sending a tell after the placement changes; the late message is lost on timeout, and the source is already gone.

## Expected

The code follows the documented order and the target acknowledges the push before the source is discarded and the placement is announced, or the spec is amended to the real order with an explicit loss window.

## Actual

Placement is announced and the source disposed before `sendPush`; timeout logs and drops.

## Evidence

- `docs/specs/SPEC-openmesh-vm.md:62` — documented order.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:874` — source removed/disposed.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:885` — push sent afterwards.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:555` — push timeout drops messages.

## Acceptance Criteria

- [ ] The implementation or the spec defines one order, and late messages survive a delayed push.
- [ ] A test delays the push and sends a tell after placement; it is processed before/at least-once.
- [ ] Full suite passes.

## Fix

The target now installs the transfer and acknowledges without broadcasting. The source keeps the closed cell until it has sent the late mailbox and received `MAILBOX_PUSH_ACK`; only then does it drop/dispose the source, apply the new placement, broadcast it, and complete the move. A push timeout finalizes the placement and fails the move with an explicit error. This matches the documented freeze → transfer → ack → push → drop → announce order.

Verification: `.\mvnw.cmd test` (72 tests, 0 failures), including migration, failover, and process-level tests.
