---
id: BUG-038
title: "Let a peer rejoin after LEAVE even when no incarnation was recorded"
category: bug
severity: high
status: fixed
labels: [membership, rejoin, liveness]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:884"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:904"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:910"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:918"
created: 2026-12-01
---

## Description

`onLeave` adds a tombstone but does not record an incarnation. The rejoin rule for tombstoned peers requires `previous != null && heartbeat.incarnation() > previous`, so a peer that sends `LEAVE` before its first heartbeat can never be re-admitted. A delayed `LEAVE` after a restarted heartbeat has the same effect.

## Reproduction

`LeaveRejoinRepro` sends `LEAVE` from `b` before any heartbeat, then a restarted `b` heartbeat:

```
after LEAVE: alive=false deadIds=[b]
after restart heartbeat: alive=false deadIds=[b]
```

## Expected

A later valid heartbeat re-admits the peer, or `LEAVE` records enough incarnation state to distinguish the restarted node.

## Actual

The tombstone is permanent.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:884` — `onLeave` adds to `left` and marks dead.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:904` — rejoin branch.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:910` — `previous == null` blocks every tombstoned peer.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:918` — incarnation is only recorded on heartbeat.

## Acceptance Criteria

- [x] A peer that sent `LEAVE` without a recorded incarnation can rejoin on a later heartbeat.
- [x] A stale delayed `LEAVE` does not permanently exclude a live restarted peer.
- [x] Regression tests cover both sequences.

## Fix

A tombstoned peer with no recorded incarnation (`previous == null`) is now re-admitted on the next heartbeat. If an incarnation was recorded, the heartbeat must still be strictly newer, so delayed heartbeats cannot undo a `LEAVE`.

Test: `LeaveRejoinTest.aPeerThatLeftBeforeItsFirstHeartbeatCanRejoin`; existing `GracefulLeaveTest` and `RejoinNeverContactedTest` remain green. Verification: `.\mvnw.cmd test` (97 tests, 0 failures).

## Regression (2026-12-01, final scan)

LEAVE carried no incarnation. A delayed LEAVE from a stopped incarnation tombstoned the peer and the restarted incarnation's heartbeat (equal to the last seen incarnation) could not rejoin: heartbeat 100, restart 200, delayed LEAVE(100), heartbeat 200 left the peer dead.

- src/main/java/org/openmesh/vm/transport/WireMessage.java:16 - Leave had only a node id.
- src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1223 - rejoin required a strictly newer incarnation than the last heartbeat.

## Fix (2026-12-01, final scan)

LEAVE now carries the sender's incarnation; tombstones are stored per incarnation (Map of peer to incarnation), and a heartbeat rejoins only when its incarnation is strictly newer than the incarnation carried by the LEAVE. StaleLeaveTest covers heartbeat 100, 200, delayed LEAVE(100), 200 (rejoins), then a current LEAVE(200) and heartbeat 200 (stays dead). SPEC 2.6/3.1 document the field.

Verification: mvnw.cmd test.

