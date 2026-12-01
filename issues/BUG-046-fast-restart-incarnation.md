---
id: BUG-046
title: "Treat a new heartbeat incarnation as a restart even before the peer is marked dead"
category: bug
severity: high
status: fixed
labels: [failure-detection, restart, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:937"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:961"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1510"
created: 2026-12-01
---

## Description

Restart reconciliation only runs inside the `dead.contains(peer)` branch. A node that restarts faster than `failureTimeout` keeps heartbeating, so it is never marked dead; its empty directory and stranded replicas are never repaired, and durable actors become unreachable.

## Reproduction

`FastRestartDurableProbe`: create a durable actor on `b`, flush, crash `b`, restart on the same port after 100 ms, wait. `a` still thinks `b` is alive, keeps the replica, `b` has no placement, and the actor cannot be queried.

## Expected

A changed incarnation for a live peer is treated as a restart: reconcile ownership, promote/reassign replicas, and resynchronize the directory.

## Actual

The restart is invisible while the peer remains `alive`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:937` — restart branch only when dead.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:961` — non-dead heartbeat only records the incarnation.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1510` — reconnect does not reconcile.

## Fix

`onHeartbeat` compares the incarnation even while the peer is alive. A higher incarnation triggers `reconcileRestart`: promote replicas owned by that peer, remove leftover placements without a replica, force a fresh full snapshot for every local actor whose replica was on it (`ActorCell.replicaRestarted`), assign missing replicas, and resend the directory. `FastRestartTest` creates and flushes a durable actor on `b`, crashes `b`, restarts it after 100 ms with a 1500 ms failure timeout, and asserts the actor is queryable from the restarted node with the flushed value and the directory has converged.

Test: `FastRestartTest.aRestartFasterThanTheFailureTimeoutRecoversDurableActors`. Verification: `.\mvnw.cmd test`.


- [x] A fast restart with a new incarnation makes its flushed durable actors queryable again.
- [x] The restarted node receives the current directory.
- [x] A regression test crashes and restarts before the failure timeout.
