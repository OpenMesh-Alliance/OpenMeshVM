---
id: BUG-045
title: "Preserve per-peer order between a tell and a following remote flush"
category: bug
severity: high
status: fixed
labels: [ordering, durability, flush, queues]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:857"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1474"
  - "docs/specs/SPEC-openmesh-vm.md:54"
created: 2026-12-01
---

## Description

Inbound `QUERY`/`MOVE`/`FLUSH` use a separate control queue while `TELL`/`STATE_SYNC` use the data queue. A tell followed by a flush from the same peer can therefore be reordered. If the flush returns before the tell is enqueued on the owner, a crash after the flush can lose a message the caller believed was covered.

## Reproduction

`QueueOrderProbe` sends a large `STATE_SYNC`, then `TELL` and `FLUSH` over one raw connection. The first reply is `FLUSH` instead of the tell acknowledgement.

## Expected

A remote `flush` observes every prior frame from the same peer, or the barrier wording is removed and the reordering is explicit.

## Actual

The flush can overtake the tell.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:857` — split control/data queues.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1474` — remote flush can return immediately.
- `docs/specs/SPEC-openmesh-vm.md:54` — flush is the state+mailbox barrier.

## Fix

Inbound data frames get a per-peer sequence number from the transport reader and mark their sequence complete when the data handler finishes. A remote `FLUSH` is still handled on the separate control queue (so a busy actor's query/flush cannot block unrelated tells), but its task first waits until every data frame received before it has completed; if the wait exceeds `callTimeout` the flush fails honestly instead of lying. `FlushOrderingTest` sends `TELL` + `FLUSH` from one raw connection for 50 rounds and asserts the tell acknowledgement is always written before the flush reply.

Test: `FlushOrderingTest.aRemoteFlushObservesAPriorTellFromTheSamePeer` (50/50 before/after ordering; it failed before the fix). `ControlQueueIsolationTest` still passes, and SPEC §3.2 documents the two per-peer queues. Verification: `.\mvnw.cmd test` (125 tests, 0 failures).

## Acceptance Criteria

- [x] A test sends `TELL` then `FLUSH` on one connection and asserts the flush observes the tell (the tell ack always precedes the flush reply).
- [x] DEBT-013 isolation still prevents a busy actor's control request from blocking unrelated tells.
- [x] `maxInboundQueue` is enforced across both queues, or the doubled bound is documented.

## Fix
