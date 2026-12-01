---
id: BUG-050
title: "Remove dead-node placements only if they are still current"
category: bug
severity: medium
status: fixed
labels: [failover, race, directory]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1708"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:39"
created: 2026-12-01
---

## Description

`removePlacementsWithoutReplica` snapshots the directory and then removes by actor id without checking the current placement. A promotion broadcast that lands during the loop can be deleted, so a survivor permanently forgets a newly promoted actor.

## Expected

Removal compares actor/epoch/node and only deletes the stale dead-node entry.

## Actual

Any current placement for the same id is removed.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1708` — unconditional removal loop.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:39` — `remove(ActorId)` has no compare.

## Fix

`Directory.removeIf(actor, nodeId, epoch)` removes a placement only while it still matches the dead node and epoch; the cleanup loop passes the snapshot's exact placement. A promotion that landed in between therefore survives. `Directory.remove(ActorId)` (unconditional) is gone.

Tests: `DirectoryConditionalRemoveTest` (newer promotion survives a stale removal; the current entry is still removed). Verification: `.\mvnw.cmd test`.


- [x] `Directory` supports conditional removal by actor and placement/epoch.
- [x] A concurrent-promotion test keeps every promoted placement on every survivor.
