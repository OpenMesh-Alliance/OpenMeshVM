---
id: BUG-026
title: "Never let failure detection wait on an actor's state lock"
category: bug
severity: high
status: fixed
labels: [failure-detection, split-brain, blocking]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:697"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1218"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1229"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:403"
created: 2026-11-30
---

## Description

The heartbeat tick calls `markDead`, which calls `handleReplicaDeath`, which calls `sendSync` and `cell.snapshot()` under the actor's `stateLock`. A long behavior therefore blocks the heartbeat timer after any replica death. Peers mark the live node dead, and with a second durable actor they promote it — false failover and split brain. This is the remaining part of BUG-004's acceptance.

## Reproduction

Nodes a/b/c, durable blocking actor on a with replica b. Crash b: a's timer blocks in `sendSync`/`snapshot`; c marks a dead at ~1.69 s and promotes a second durable actor; a and c diverge (a=6, c=5). Thread dump shows `openmesh-a-timer BLOCKED` in `ActorCell.snapshot`.

## Expected

Failure detection and replica repair never wait on actor locks; promotion/replica-switch work runs off the heartbeat thread (e.g. on the actor executor) or uses only volatile state.

## Actual

The heartbeat timer blocks in `handleReplicaDeath` → `sendSync` → `snapshot`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:697` — heartbeat tick.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1218` — `markDead` → replica repair.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1229` — `sendSync` from the timer.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:403` — snapshot locks.

## Acceptance Criteria

- [ ] A busy actor plus replica death does not delay heartbeats or cause promotion.
- [ ] Replica repair/promotion work is off the failure-detection thread.
- [ ] A threaded regression test asserts no `BLOCKED` timer and no divergent copies.
- [ ] Full suite passes.

## Fix

Replica repair after a peer death runs on the actor executor, not the heartbeat timer, so a busy actor cannot block failure detection.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
