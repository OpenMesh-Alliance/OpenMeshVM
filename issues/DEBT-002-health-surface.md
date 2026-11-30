---
id: DEBT-002
title: "Expose a node health and replication snapshot"
category: debt
severity: medium
status: fixed
labels: [observability, operations]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:279"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:271"
  - "src/main/java/org/openmesh/vm/cli/NodeMain.java:52"
  - "docs/specs/SPEC-openmesh-vm.md:99"
created: 2026-11-30
---

## Description

The node holds the operational state needed for health (`cells`, `replicas`, `pendingTells`, `moves`, `flushWaiters`, `alive`, `dead`, `lastSeen`) but exposes only id, port, peers, and peer-level `isAlive`. There is no readiness/health snapshot and the CLI has no `STATUS`, so operators cannot see actor counts, replica counts, pending tells, dead peers, or replication lag until a query or flush times out.

## Reproduction

Start a node and list the public API (`OpenMeshNode.java` public methods); there is no health/status accessor. `NodeMain` accepts no `STATUS` command.

## Expected

A public health snapshot (and/or `NodeMain STATUS`) reports started state, local actors, replicas, dead peers, pending tells, and oldest flush/replication lag.

## Actual

Only `nodeId`, `port`, `peerIds`, `isAlive` are public; test-only accessors are package-private.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:279` — public surface ends at peer liveness.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:271` — replica/cell accessors are explicitly test-only.
- `src/main/java/org/openmesh/vm/cli/NodeMain.java:52` — CLI command set has no status/health command.
- `docs/specs/SPEC-openmesh-vm.md:99` — architecture describes replicator/failure detector as components without an observable surface.

## Acceptance Criteria

- [ ] A public health snapshot or `STATUS` reports started, local actors, replicas, dead peers, pending tells, and replication/flush lag.
- [ ] A test verifies values after create, replication, and peer death.
- [ ] Full suite passes.

## Fix

Added `OpenMeshNode.health()` returning an immutable `NodeHealth` snapshot: started/closed state, local actors, held replicas, peers/alive/dead, pending tells/pushes/moves, directory entries, pending flushes, unsynced mailboxes, and actors lagging replica acknowledgement. `NodeMain` exposes the same data through `STATUS`.

Tests: `HealthSnapshotTest.reportsLocalActorsAndDirectoryEntries`, `reportsReplicationStateOnOwnerAndReplica`. Verification: `.\mvnw.cmd test` (51 tests, 0 failures).
