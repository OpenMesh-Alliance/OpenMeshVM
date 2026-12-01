---
id: BUG-040
title: "Treat byte-full local mailboxes as full instead of deferring the tell"
category: bug
severity: medium
status: fixed
labels: [mailbox, backpressure, delivery]
files:
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:210"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:231"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:590"
  - "docs/specs/SPEC-openmesh-vm.md:64"
created: 2026-12-01
---

## Description

`isFull()` checks only the message count. When `offer` rejects because of the byte budget, `routeTell` sees `isFull()==false` and defers the message into `pendingTells` as if the cell were closing. The tell can then be delivered later, so the documented per-actor byte bound does not behave like the count bound.

## Reproduction

`MailboxByteProbe` with `maxMailboxBytes(100)`:

```
byte-full: mailboxDepth=1 pendingTells=1
byte-full after release: pendingTells=0
count-full: mailboxDepth=1 pendingTells=0
```

## Expected

Count-full and byte-full are both documented rejections with the same backpressure behavior; neither silently becomes a retry.

## Actual

A byte-full local tell is retained and later delivered.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:210` — `isFull` ignores bytes.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:231` — `offer` rejects on bytes.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:590` — `routeTell` defers when `isFull` is false.
- `docs/specs/SPEC-openmesh-vm.md:64` — mailbox-bound rejection contract.

## Acceptance Criteria

- [x] `offer`/`isFull` distinguish count-full, byte-full, and closed.
- [x] Count-full and byte-full follow the same documented path.
- [x] A regression test asserts the byte-full tell is rejected or definitively queued.

## Fix

`isFull` now takes the incoming payload size and checks both the message count and the mailbox byte budget. A local tell rejected for bytes is dropped as a full mailbox instead of being deferred into `pendingTells`.

Test: `MailboxByteFullTest.aByteFullTellIsRejectedInsteadOfDeferred`. Verification: `.\mvnw.cmd test` (101 tests, 0 failures).
