---
id: PERF-016
title: "Promote a dead node's replicas in bounded batches"
category: debt
severity: medium
status: open
labels: [performance, failover, promotion, backpressure]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1747"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1803"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1839"
created: 2026-12-01
---

## Description

`promoteReplicas` copies the entire replica map and promotes every actor owned by the dead node
in one task. Each promotion broadcasts a placement and sends a full state+mailbox sync. The
directory cleanup immediately afterwards also snapshots the whole directory. PERF-014 paced
replica assignment and replica-death repair, but not promotion.

## Reproduction

A three-node cluster with thousands of actors owned by A; kill A and observe a single promotion
task emitting roughly two frames per promoted actor per peer into the bounded outbound queues.

## Expected

Promotion is chunked with a batch size like `ReplicaRepair.BATCH` and reschedules the remainder.

## Actual

One unpaced pass for the whole dead node.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1747` — whole replica map copy.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1803` — per-actor broadcast + sync.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1839` — whole directory snapshot.
- `issues/PERF-014-unpaced-replica-resync.md` — only assignment/repair were paced.

## Acceptance Criteria

- [ ] A large promotion completes with bounded per-step work and no outbound-queue drops.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
