---
id: PERF-009
title: "Coalesce concurrent flushes into one state-plus-mailbox snapshot"
category: debt
severity: medium
status: fixed
labels: [flush, allocation, coalescing]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:568"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1375"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:739"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:448"
created: 2026-12-01
---

## Description

Every admitted flush schedules its own `sendSync(cell, true)`, which copies the whole mailbox and state. Concurrent flushes for the same actor/version therefore duplicate work; one ack would satisfy all waiters. SEC-009 capped the waiter count but not the snapshot count.

## Expected

At most one full snapshot is in flight per actor/version; additional waiters share its ack.

## Actual

N concurrent flushes create N full mailbox copies and encodes.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:568` — local flush schedules a snapshot.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1375` — remote flush does the same.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:739` — snapshot copies state and mailbox.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:448` — the mailbox list is copied.

## Acceptance Criteria

- [x] 100 concurrent flushes at one version produce at most one full snapshot and one encode.
- [x] All waiters complete from the same ack.

## Fix

`ActorCell.reserveFlushSnapshot` atomically returns the in-flight full snapshot when it already covers the requested state/mailbox versions; only the first caller sends. Waiters share that snapshot id and complete from its ack. The reservation is cleared on ack or when the snapshot cannot be encoded.

Test: `FlushCoalescingTest.concurrentFlushesShareOneInFlightFullSnapshot`. Verification: `.\mvnw.cmd test` (108 tests, 0 failures).
