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

## Regression (2026-12-01, round 2)

The receiver-side barrier was not enough. `PERF-016`'s outbound classification put `FLUSH` on the prioritized control queue, so a flush enqueued after a tell could be written first by the *sender*; the owner then snapshots before the tell arrives, and SPEC §3.2's "a tell sent before a flush is included" is violated. `FlushOrderingTest` missed it because it drives a raw `TestPeer` and never uses the sender's outbound queues.

- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:556` - `Flush` classified as control.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:612` - the writer drains control before data.

Acceptance: a flush request keeps wire order with earlier tells; its reply stays prioritized. `FlushWireOrderTest` covers the classification and the wire order.

## Fix (2026-12-01, round 2)

`Flush` requests are data-class (ordered with tells); only their replies remain control. `FlushWireOrderTest` asserts the classification and drives tell/tell/flush behind a blocked writer.

Verification: `.\mvnw.cmd test`.


## Acceptance Criteria

- [x] A test sends `TELL` then `FLUSH` on one connection and asserts the flush observes the tell (the tell ack always precedes the flush reply).
- [x] DEBT-013 isolation still prevents a busy actor's control request from blocking unrelated tells.
- [x] `maxInboundQueue` is enforced across both queues, or the doubled bound is documented.

## Fix
