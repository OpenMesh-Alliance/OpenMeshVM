---
id: SEC-009
title: "Bound pending flush waiters and their timers"
category: security
severity: medium
status: fixed
labels: [resource-exhaustion, flush, timers]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1622"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1905"
created: 2026-11-30
---

## Description

Every remote `FLUSH` for an actor with an unsynced replica added a `FlushWaiter` and a timer task. There was no node-wide bound, so a peer could send unbounded flushes, retaining futures, waiters, and scheduled tasks until each actor's deadline.

## Reproduction

Send `FLUSH` for a durable actor whose replica is unreachable: each frame creates a waiter and a timer entry; 100k frames retain 100k waiters.

## Expected

A configurable node-wide cap rejects excess flushes immediately, locally with an `IllegalStateException` and remotely with `FLUSH_REPLY(ok=false)`.

## Actual

Unbounded waiter and timer growth.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1622` — `addFlushWaiter` had no cap.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1905` — no builder option.

## Acceptance Criteria

- [ ] `maxFlushWaiters` bounds the node-wide count; overflow is rejected before scheduling.
- [ ] Ack, timeout, remove, and failure paths decrement the count exactly once.
- [ ] A regression test saturates the cap and recovers afterwards.
- [ ] Full suite passes.

## Fix

Added `Builder.maxFlushWaiters` (default 10,000) and an atomic counter. `addFlushWaiter` returns false at the cap; local flushes throw, remote flushes receive a failed reply, and no timer or sync task is created. Every completion path releases exactly one slot.

Test: `FlushWaiterCapTest.pendingFlushesAreCappedInsteadOfGrowingWithoutBound`. Verification: `.\mvnw.cmd test` (89 tests, 0 failures).
