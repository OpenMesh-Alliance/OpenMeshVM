---
id: DEBT-024
title: "Share the flush reservation and waiter sequence between local and remote paths"
category: debt
severity: medium
status: fixed
labels: [refactoring, flush, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:600"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1650"
created: 2026-12-01
---

## Description

`flushLocal` and `onFlushRequest` each carry their own copy of the same sequence: durable check, replica check, durability short-circuit, reserve snapshot, register waiter, async send, and a post-registration durability re-check. The remote path even inlines the condition that `flushIsDurable` encapsulates. Two earlier fixes (BUG-014's no-replica reply and BUG-049's timeout) had to be applied twice, and BUG-053's race fix also touched both.

## Expected

One private helper performs reserve/register/send/immediate-completion; both callers supply only their completion callback and error/unsupported behaviour.

## Actual

The sequence is duplicated and drifts.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:600` — local sequence.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1650` — remote copy.

## Acceptance Criteria

- [x] A single helper owns reservation, waiter registration, send, and the completion re-check.
- [x] No inline copy of the durability condition remains.
- [x] `RemoteFlushContractTest`, `FlushTimeoutTest`, and `FlushCompletionRaceTest` stay green.

## Fix

## Fix

`beginFlush` now owns reservation, waiter registration, the async send, and the immediate-completion re-check; it completes the caller's future or sends the reply itself. `flushLocal` and `onFlushRequest` keep only their contract checks and error mapping, and the remote path no longer inlines the durability condition.

Verification: `RemoteFlushContractTest`, `FlushTimeoutTest`, `FlushCompletionRaceTest`, `FlushSnapshotAckTest`, and `FlushWaiterCapTest` stay green; `.\mvnw.cmd test` passes.

## Fix (2026-12-01, final scan)

onStateAck now completes through completeFlush instead of an inline reply/future branch; the mailbox byte sum in onStateSync uses WireSize.

