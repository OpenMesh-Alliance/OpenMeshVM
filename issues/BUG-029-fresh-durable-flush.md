---
id: BUG-029
title: "Do not report a fresh durable actor as flushed before a replica acked"
category: bug
severity: high
status: fixed
labels: [durability, flush]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:541"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:60"
created: 2026-11-30
---

## Description

`lastAckedVersion == version == 0` made a never-acknowledged replica look durable. The one-shot create sync was not retried and `flush` returned 0 immediately, forever, while health reported no lag.

## Reproduction

Create a durable actor while the replica node is down; `flush` returns 0; start the replica; it never receives state; crash the owner → actor lost.

## Expected

`flush` succeeds only after a replica has acknowledged the current snapshot; a fresh actor without an ack fails or waits.

## Actual

Version-0 comparison returns success.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:541` — early return.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:60` — counters start at 0.

## Acceptance Criteria

- [ ] A fresh durable actor with no replica ack makes `flush` fail at the timeout.
- [ ] Once the replica joins and acks, `flush` succeeds and the replica exists.
- [ ] Full suite passes.

## Fix

Added an explicit per-replica `replicaSynced` flag, reset on every replica change and set only on `STATE_ACK`. `flush` requires it in addition to the version comparison; the initial create/flush sync carries the mailbox.

Test: `FreshDurableFlushTest.aFreshDurableActorIsNotFlushedGreenWithoutAReplica`. Verification: `.\mvnw.cmd test` (80 tests, 0 failures).
