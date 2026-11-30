---
id: BUG-002
title: "Drop stale replicas when an actor moves"
category: bug
severity: critical
status: fixed
labels: [data-loss, migration, replication, placement]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:582"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:603"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:684"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:716"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:29"
created: 2026-11-30
---

## Description

A move clears replica data on the target node but does not tell the old replica to forget the actor, and an incoming `PLACEMENT` never removes replica entries. In a 3+ node cluster the old replica keeps `ReplicaData` whose `ownerNode` is the former owner. If that owner dies later, the stale replica is promoted at `epoch + 1`; the equal-epoch tie-break can make it beat the current owner, resurrecting old state and silently overwriting newer writes.

## Reproduction

1. Nodes `a`, `b`, `d` (`d` is the replica, `d > b` lexicographically).
2. Create a durable actor on `a`, write value 3, `flush`.
3. `move` the actor to `b`, write value 10 on `b`, `flush`.
4. Kill `a` and observe that `d` promotes its stale value 3 and wins the placement over `b`.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-repro\src\org\openmesh\vm\runtime\ReproStaleReplica.java`.

## Expected

After a move, no node outside the new owner's replica set retains usable `ReplicaData` for the actor, or promotion ignores replicas whose `ownerNode` no longer matches the placement owner. The final observed value is 10.

## Actual

Observed from the harness:

```
after move: b=Placement[actor=x1, nodeId=b, epoch=2, ...] d.replica=a/v2
b holds value=10
INFORMATION: promoted x1 from a at version 2
after a leaves: b.placement=Placement[actor=x1, nodeId=d, epoch=2, ...]
                b.localCells=1 observed value=3 from d
REPRODUCED: stale replica resurrected value 3, losing b's value 10
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:582` — clears replica data only on the target.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:603` — the old owner never notifies the old replica.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:469` — `PLACEMENT` updates the directory but not `replicas`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:684` — promotion accepts any replica whose `ownerNode` is the dead node.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:716` — promotion uses `epoch + 1`, enabling the tie-break to override the live owner.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:29` — equal-epoch tie-break by greater node id.

## Acceptance Criteria

- [ ] A 3-node move leaves no promotable stale replica, or stale replicas are rejected because their `ownerNode` is no longer current.
- [ ] The 3-node repro ends with value 10 and one owner.
- [ ] Full suite passes.

## Fix

Every accepted `PLACEMENT` now reconciles local replica state: a replica whose recorded owner differs from the effective placement owner (or an actor now owned locally) is dropped. Promotion additionally refuses a replica when the directory already names a different live owner with an equal or higher epoch, so a missed placement cannot resurrect stale state.

Test: `StaleReplicaTest.placementFromANewOwnerDropsTheOldReplica`. Verification: `.\mvnw.cmd test` (36 tests, 0 failures).
