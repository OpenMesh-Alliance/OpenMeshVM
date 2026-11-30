---
id: BUG-030
title: "Replace a replica when the owner/epoch changes at the same version"
category: bug
severity: high
status: fixed
labels: [migration, replication, durability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:947"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:964"
created: 2026-11-30
---

## Description

After a move, the new owner may select the old replica, which holds the same state version under the old owner. `onStateSync` compared only versions, discarded the new-owner snapshot, and did not ack; the placement announcement then dropped the old replica. The actor was left durable in bookkeeping but with no replica.

## Reproduction

3-node move where the new owner's rendezvous choice is the old replica: sync discarded, old replica dropped, no retry; crashing the new owner loses the actor.

## Expected

A snapshot from a different owner/epoch replaces the existing replica even at the same version, and is acknowledged.

## Actual

Equal-version old-owner data wins; sync discarded.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:947` — version-only comparison.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:964` — discard path.

## Acceptance Criteria

- [ ] A new-owner sync at the same version replaces the replica and is acked.
- [ ] A move leaves a live replica on the target's chosen node.
- [ ] Full suite passes.

## Fix

`onStateSync` treats a different owner or epoch as a replacement reason (`ownerChanged`), stores the snapshot, and acknowledges. A state-only sync clears the stale mailbox instead of carrying it into a newer state.

Test: `ReplicaOwnerChangeTest.aSnapshotFromANewOwnerReplacesAnEqualVersionSnapshot`. Verification: `.\mvnw.cmd test` (80 tests, 0 failures).
