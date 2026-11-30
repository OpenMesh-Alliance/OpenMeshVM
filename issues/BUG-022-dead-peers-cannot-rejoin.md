---
id: BUG-022
title: "Allow a restarted or recovered peer to rejoin"
category: bug
severity: critical
status: fixed
labels: [membership, recovery, availability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1218"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:806"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1476"
created: 2026-11-30
---

## Description

`markDead` adds a peer to a permanent `dead` set with no removal path. Heartbeats from dead peers are ignored, broadcasts skip them, and the existing `incarnation` field is never checked. A restart, container reschedule, or partition longer than `failureTimeout` removes a node forever and both sides stop exchanging heartbeats.

## Reproduction

`Rejoin`: two nodes, durable actor, stop B past the timeout, start B2 with the same id/port. Observed `a sees b alive=false`, `b2 sees a alive=false`, `a.deadIds=[b]`, and `b2` cannot query the actor.

## Expected

A heartbeat with a newer incarnation re-admits the peer, clears dead/last-seen state, and resynchronizes directory/replicas.

## Actual

Permanent partition.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1218` — `dead.add`, no removal.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:806` — heartbeats from dead ignored.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1476` — broadcasts skip dead.

## Acceptance Criteria

- [ ] A restarted peer with a newer incarnation is re-admitted and both nodes see each other alive.
- [ ] Directory/replicas are resynchronized after rejoin.
- [ ] Two-node restart test after the failure timeout passes.
- [ ] Full suite passes.

## Fix

Incarnation is now wall-clock based; a heartbeat from a dead peer with a newer incarnation clears its dead state, marks it alive again, and triggers a directory bootstrap.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
