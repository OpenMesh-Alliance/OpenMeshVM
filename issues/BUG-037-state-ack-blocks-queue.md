---
id: BUG-037
title: "Record STATE_ACK without taking the actor state lock on the peer queue"
category: bug
severity: high
status: fixed
labels: [replication, queueing, head-of-line, liveness]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1138"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:824"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:134"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:281"
created: 2026-12-01
---

## Description

`onStateAck` calls `cell.markAcked`, which synchronizes on the actor's `stateLock` while the behavior holds it. `STATE_ACK` still runs on the per-peer data queue, so an ack for a blocked actor stalls every later frame from that peer, including tells to unrelated actors.

## Reproduction

`AckBlocksPeerQueueRepro` blocks a gate actor, then sends `StateAck(gate,0)` followed by a tell to a healthy counter from the same peer:

```
while gate is busy: counter=0
after releasing gate: counter=1
```

The counter tell is delayed by the gate actor.

## Expected

Ack bookkeeping is non-blocking and does not delay other frames.

## Actual

The ack waits for the behavior to finish on the per-peer serial path.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1138` — `onStateAck` calls `markAcked`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:824` — control isolation covers query/move/flush, not `STATE_ACK`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:134` — `markAcked` takes `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:281` — behavior execution holds `stateLock`.

## Acceptance Criteria

- [x] Ack bookkeeping uses atomics or a lock not held during behavior execution.
- [x] A tell to a healthy actor is processed while an ack for a blocked actor is pending.
- [x] A regression test covers this ordering.

## Fix

`markAcked` now uses a dedicated ack lock instead of the actor's `stateLock`, so recording an acknowledgement never waits for the behavior handler and cannot block the per-peer data queue.

Test: `StateAckQueueTest.anAckForABusyActorDoesNotBlockOtherPeerTraffic`. Verification: `.\mvnw.cmd test` (96 tests, 0 failures).
