---
id: BUG-051
title: "Clear the dirty flag only for the acknowledged version"
category: bug
severity: medium
status: fixed
labels: [replication, race, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1197"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:361"
created: 2026-12-01
---

## Description

`onStateAck` reads the cell version and then calls `clearDirty()` outside the state lock. If the actor processes a newer message in between, the ack clears the newer dirty flag and the last state version is never replicated.

## Expected

Dirty is cleared only when the version still equals the acknowledged version.

## Actual

A newer dirty state can be lost until another message or flush.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1197` — read then clear.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:361` — version increment and dirty set under the state lock.

## Fix

The separate `dirty` flag is gone. `ActorCell.isDirty()` derives the condition from `version > lastAckedVersion` (acknowledgement read first, so a version advancing in between still counts as dirty). `onStateAck` only calls `markAcked(version)`, which is monotonic under `ackLock`. An older acknowledgement can therefore no longer hide a newer state, and the handler stays lock-free: blocking on the actor's `stateLock` had broken `StateAckQueueTest`'s requirement that an ack for a busy actor does not stall other peer traffic.

Test: `ClearDirtyRaceTest.anOlderAcknowledgementCannotHideANewerVersion`. Verification: `.\mvnw.cmd test`.


- [x] Dirty clearing is version-conditional under the same lock/CAS.
- [x] A stress test asserts the replica reaches the final version after the owner idles.
