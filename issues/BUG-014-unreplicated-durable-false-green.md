---
id: BUG-014
title: "Make durable actors without a replica visible and flush honest"
category: bug
severity: high
status: fixed
labels: [durability, flush, observability]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:218"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:474"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:265"
  - "src/main/java/org/openmesh/vm/runtime/NodeHealth.java:9"
created: 2026-11-30
---

## Description

A durable actor created without a live peer gets no replica and no warning. `flush` then returns the current version immediately, and health shows no indication that the actor is unprotected. A caller reasonably treats a successful `flush` as a durability barrier and loses state on node death. The `flush` Javadoc also promises replication unconditionally.

## Reproduction

Single-node durable actor: `flush` returned `1`; health showed `heldReplicas=0`, `replicationLagActors=0`, and zero WARN/ERROR records. After replica death the warning is emitted only once, not in health.

## Expected

Creating or flushing a durable actor without a replica logs `WARN` with the actor id; health/`STATUS` reports the count of durable local actors with no replica; `flush` Javadoc states that a no-replica return is not a durability guarantee.

## Actual

Silent false-green.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:218` — `chooseReplica` may return null with no log.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:474` — `flushLocal` returns version when `replicaNode == null`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:265` — Javadoc promises an acknowledged replication.
- `src/main/java/org/openmesh/vm/runtime/NodeHealth.java:9` — no unreplicated count.

## Acceptance Criteria

- [ ] Creating/flushing a durable actor with no replica logs `WARN` once per actor (rate-limited) with its id.
- [ ] Health/`STATUS` reports durable local actors without a replica.
- [ ] `flush` Javadoc documents the no-replica and volatile behavior.
- [ ] Tests cover create-without-peer and replica-death paths.
- [ ] Full suite passes.

## Fix

Creating a durable actor with no live replica now logs `WARN` with the actor id; a `flush` on such an actor logs a warning and its Javadoc states that the immediate return is not a durability guarantee. `NodeHealth` already reports `unreplicatedDurableActors`, so `STATUS` shows the condition continuously.

Test: `UnreplicatedDurableTest.aDurableActorWithoutReplicaIsLoudAndVisible`. Verification: `.\mvnw.cmd test` (67 tests, 0 failures).
