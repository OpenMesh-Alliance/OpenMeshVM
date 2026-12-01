---
id: PERF-014
title: "Do not dispatch a replication task for a dirty actor whose mailbox is non-empty"
category: debt
severity: high
status: fixed
labels: [replication, hot-path, scheduling]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:735"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:745"
created: 2026-12-01
---

## Description

After the BUG-036 guard, every dirty durable actor with a non-empty mailbox still passes `beginSync()` and schedules a task, which then immediately does nothing. Under load this is a no-op virtual-thread task per actor per tick.

## Reproduction

`PerfProbe tickcost 2000 3`: 2000 backlogged durable actors raise CPU from 0.5–4.3 % idle to 72.7–93.2 % busy with zero state syncs sent (≈20 µs per no-op task).

## Expected

The cheap "mailbox non-empty" condition is evaluated before dispatch; no task is submitted for a cell that cannot send.

## Actual

Each actor dispatches a no-op task every tick.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:735` — tick condition.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:745` — no-op guard inside the dispatched task.

## Fix

`replicatorTick` checks `mailboxDepth() == 0` before `beginSync()`/dispatch, so a backlogged actor is skipped entirely instead of scheduling a task that immediately does nothing. The old inner guard is gone. `replicationDispatches()` exposes the tick count for the regression test.

Test: `ReplicationTickTest.aBackloggedDurableActorDoesNotDispatchNoopReplicationTasks`: with the old dispatch logic the count grew from 17 to 47 in 600 ms for one backlogged actor; with the fix it stays flat, and a drained dirty actor still triggers a sync. Verification: `.\mvnw.cmd test` (131 tests, 0 failures).


- [x] A non-empty mailbox skips `beginSync()`/dispatch entirely.
- [x] The tick-cost probe shows busy CPU within noise of idle.
- [x] BUG-036 semantics and replication tests remain green.
