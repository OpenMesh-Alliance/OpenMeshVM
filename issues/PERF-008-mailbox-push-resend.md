---
id: PERF-008
title: "Back off and track progress for late-mailbox pushes"
category: debt
severity: medium
status: fixed
labels: [migration, retry, amplification]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:638"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1129"
created: 2026-11-30
---

## Description

`PendingPush` is re-sent unconditionally every 200 ms until ack or the 5 s deadline, with no per-attempt backoff or progress tracking. A 10k-message, ~8 MB late mailbox is re-encoded and written ~25 times (~200 MB) when the ack is lost.

## Reproduction

Move with a 10k late mailbox and drop the `MAILBOX_PUSH_ACK`: ~25 full resends in 5 s.

## Expected

Pushes use backoff/chunked progress like tell retries, and the cost is bounded by the mailbox size, not retries × size.

## Actual

Full resend every 200 ms.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:638` — retry loop.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1129` — push state.

## Acceptance Criteria

- [ ] Push retries back off and/or track acknowledged chunks.
- [ ] A lost-ack probe shows bounded bytes on the wire.
- [ ] Full suite passes.

## Fix

Each pending push tracks its next attempt. Retries start at `retryInterval` and double up to 1 s, while the original call deadline still bounds the total. The mailbox is encoded only when a retry is due.

Test: `MailboxPushBackoffTest.aLostAckDoesNotResendTheWholeMailboxEveryTick` configures a 20 ms retry interval, drops the ack, and asserts at most 12 full resends in 1.2 s (the old loop did roughly 60). Verification: `.\mvnw.cmd test` (89 tests, 0 failures).
