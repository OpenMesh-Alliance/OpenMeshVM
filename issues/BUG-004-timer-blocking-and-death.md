---
id: BUG-004
title: "Isolate periodic tasks from blocking locks and uncaught exceptions"
category: bug
severity: high
status: fixed
labels: [failure-detection, replication, split-brain]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:90"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:129"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:426"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:447"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:151"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:219"
created: 2026-11-30
---

## Description

Heartbeat, replication, and tell-retry tasks share one scheduled thread. `replicatorTick` scans every cell and calls `isDirty`/`snapshot`, both of which need the actor's `stateLock`, which is held while behavior runs. A slow actor therefore prevents the next heartbeat from being sent, so peers promote its replicas. Separately, none of the three ticks catches exceptions; one throwing promotion or factory permanently cancels that `scheduleAtFixedRate` task with no log, silently disabling heartbeat/replication for the rest of the process.

## Reproduction

1. Set `failureTimeout` to 800 ms and start two nodes.
2. Send a message to an actor whose handler sleeps for 3 seconds.
3. Observe the peer mark the node dead and promote the actor while the original node is alive.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-repro\src\org\openmesh\vm\runtime\ReproSlowActorStall.java`.

For the timer death, make an actor factory throw during promotion and then check whether a second dead peer is still detected.

Harness: `ReproTimerDeath.java` in the same directory.

## Expected

A slow handler does not cause false failure detection. An exception in one periodic task is logged and does not cancel later executions.

## Actual

```
a is still alive and has 1 cell(s); b placement=... nodeId=b ... b localCells=1
INFORMATION: node a is dead
INFORMATION: promoted slow-1 from a at version 1
REPRODUCED: a slow actor starved heartbeats and split ownership
```

```
replica on b: true
INFORMATION: node a is dead
isAlive(a)=false isAlive(c)=true b.localCells=0
REPRODUCED: a was marked dead (promotion threw) and c was never checked again
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:90` — single-thread timer executor.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:129` — heartbeat, replicator, retry share it.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:426` — replicator scans all cells.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:447` — heartbeat tick calls `markDead`/`send` without isolation.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:151` — `isDirty` takes `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:219` — behavior runs while holding `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:341` — no `try/catch` around the scheduled ticks.

## Acceptance Criteria

- [ ] A 3-second handler with an 800 ms failure timeout does not cause promotion; placement and local cell counts stay unchanged.
- [ ] A `RuntimeException` during one promotion/replication tick does not cancel later heartbeats or replication.
- [ ] A dirty/durable set or equivalent removes per-cell lock work from the tick.
- [ ] Full suite passes.

## Fix

Heartbeat/retry and replication now run on separate scheduled executors, so a replication snapshot waiting on an actor's `stateLock` cannot starve heartbeats. Every tick is wrapped by `safeTick`, which logs a `Throwable` and lets `scheduleAtFixedRate` continue. Transport readers also stop blocking on actor locks: heartbeats and placements are handled inline, all other messages are serialized per peer on the actor executor (`SerialExecutor`), preserving wire order without blocking liveness messages.

Test: `TimerIsolationTest.aSlowActorDoesNotStarveHeartbeats` runs a 3 s handler with an 800 ms failure timeout and asserts the peer stays alive with no promotion. Verification: `.\mvnw.cmd test` (38 tests, 0 failures).
