---
id: DEBT-013
title: "Do not let queries/moves on a busy actor block all traffic from a peer"
category: debt
severity: medium
status: fixed
labels: [queueing, latency, head-of-line]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:750"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1198"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:445"
created: 2026-11-30
---

## Description

Non-liveness frames are strictly serialized per peer. `QUERY`/`FLUSH`/`MOVE` handlers wait on the actor's `stateLock` (or freeze), so a 2 s handler blocks every subsequent frame from that peer; 4,096 queued tells are then dropped and retried.

## Reproduction

Peer B sends QUERY for a 2 s actor followed by 5,000 tells: the query blocks the per-peer queue ~2 s, later tells hit `maxInboundQueue` and drop.

## Expected

Control requests that may wait on actor locks run off the per-peer serial path (or the queue is split by actor/priority), so healthy actors and tells keep flowing.

## Actual

One slow actor stalls all traffic from that peer.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:750` — per-peer serial queue.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1198` — query handler.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:445` — state view lock.

## Acceptance Criteria

- [ ] A QUERY/MOVE for a busy actor does not block unrelated frames from the same peer.
- [ ] A burst probe shows no tell drops caused solely by a control request.
- [ ] Full suite passes.

## Fix

`QUERY`, `MOVE`, and `FLUSH` are dispatched to a separate, bounded per-peer control queue instead of the data queue. A control request blocked on an actor lock no longer holds up tells or other frames, and the control queue keeps the same `maxInboundQueue` bound so it cannot grow without limit.

Test: `ControlQueueIsolationTest.aQueryOnABusyActorDoesNotBlockOtherTrafficFromThePeer` blocks one actor with a query and verifies a tell to a healthy actor is processed. Verification: `.\mvnw.cmd test` (89 tests, 0 failures).
