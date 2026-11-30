---
id: BUG-009
title: "Handle replica-node death for durable actors"
category: bug
severity: medium
status: fixed
labels: [replication, durability, failure-detection]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:674"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:426"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:350"
  - "docs/specs/SPEC-openmesh-vm.md:271"
created: 2026-11-30
---

## Description

When a replica node dies, `markDead` promotes its replicas and removes placements, but never clears or re-chooses the `replicaNode` of locally owned durable actors. The owner keeps syncing to the dead node, so the actor silently stops being durable and `flush` blocks for the full call timeout. The limitations section does not mention this.

## Reproduction

1. Two nodes, durable actor on `a`, `flush` to confirm replication.
2. Close or kill `b`; wait until `a.isAlive("b") == false`.
3. `tell`, then `flush` — observe `IllegalStateException: flush timed out`.

## Expected

Replica death is handled: the actor is marked unreplicated and `flush` fails fast with a clear error, or a new replica is chosen. The behavior is documented in the limitations.

## Actual

`cell.replicaNode()` still points at the dead node; the replicator keeps sending; `flush` waits for an ack that never comes and only reports a generic timeout after `callTimeout`.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:674` — `markDead` has no owner-side replica cleanup.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:426` — replicator keeps using `replicaNode()`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:350` — `flushLocal` waits for the deadline.
- `docs/specs/SPEC-openmesh-vm.md:271` — limitations omit replica-node loss.

## Acceptance Criteria

- [ ] Replica death marks the actor unreplicated or chooses a new replica; `flush` fails fast with a specific error.
- [ ] The documented limitations include replica-node loss.
- [ ] A test kills the replica and asserts the chosen behavior.
- [ ] Full suite passes.

## Fix

`markDead` now reconciles replica ownership for locally owned actors: if the dead node was the replica, the owner chooses another live node and immediately syncs, or clears the replica. Without a replacement, pending flush waiters are failed with a specific reason and `flush` returns the current version immediately; a `WARN` records that the actor is no longer durable. The limitation is documented in the spec and README.

Test: `ReplicaDeathTest.replicaDeathMarksTheActorUnreplicatedAndFlushFailsFast`. Verification: `.\mvnw.cmd test` (49 tests, 0 failures).
