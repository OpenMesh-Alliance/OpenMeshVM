---
id: BUG-015
title: "Stop one busy actor from stalling replication for every actor"
category: bug
severity: high
status: fixed
labels: [replication, availability, head-of-line]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:571"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:582"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:588"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:134"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:234"
created: 2026-11-30
---

## Description

The single replication thread iterates all cells and calls `replicaNode()`, `isDirty()`, and `sendSync()` -> `snapshot()`, all of which take the actor's `stateLock`. A behavior holds that lock for its whole handler. One busy actor therefore blocks the replication tick for every durable actor on the node, so replicas lag until the actor finishes and `flush` times out.

## Reproduction

A quiet durable actor is told every 100 ms; a second durable actor has a 20k backlog and a 2 ms handler. With the busy actor present, `quiet-1 syncs=2` in 20 s (control: 51 syncs, p90 100 ms). A thread dump shows the replication thread `BLOCKED` in `ActorCell.replicaNode`. Harness: `HeadOfLineProbe` under `C:\Users\maxbo\AppData\Local\Temp\opencode\perf-probe\`.

## Expected

One slow actor does not prevent other actors' snapshots from being sent. Replication work for a cell may wait on that cell, but not on the shared tick.

## Actual

The tick blocks on the first locked cell and stops all replication.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:571` — single replication thread.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:582` — `cell.replicaNode()` under `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:588` — `cell.snapshot()` under `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:134` — `replicaNode` synchronized.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:234` — behavior holds `stateLock`.

## Acceptance Criteria

- [ ] With the busy+quiet probe, the quiet actor receives syncs at p90 <= ~150 ms and `replicationLagActors` does not stay elevated.
- [ ] No replication thread is blocked on a cell lock for more than one tick.
- [ ] A regression test covers a blocked/slow actor plus a second durable actor.
- [ ] Full suite passes.

## Fix

The replication tick no longer snapshots cells on its own thread. It selects dirty/unsynced cells using volatile flags, claims each cell with a per-cell `beginSync()` flag, and submits `sendSync` to the actor executor (virtual threads); `endSync()` releases the claim. A busy actor can only delay its own snapshot, not the tick or other actors.

Test: `ReplicationIsolationTest.aBusyActorDoesNotStopReplicationOfOthers` replicates 100 quiet actors while one actor is blocked. Verification: `.\mvnw.cmd test` (68 tests, 0 failures).
