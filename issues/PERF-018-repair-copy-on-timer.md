---
id: PERF-018
title: "Keep replica-repair snapshot copies off the replication timer and bound them by bytes"
category: debt
severity: medium
status: fixed
labels: [performance, replication, repair, scheduling]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1824"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1838"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:836"
created: 2026-12-01
---

## Description

`pumpReplicaRepairs` copies up to 128 full snapshots (state plus mailbox) inline on the single `-replication` timer thread, and its pressure check counts queued frames, not retained bytes. A batch of large mailboxes can copy hundreds of MB on that thread while it also drives every replication tick.

## Reproduction

Static pattern: two nodes, many durable actors with multi-MiB mailboxes created while the replica is absent, then join the peer. The repair pump copies 128 actors per batch on the replication timer; with the default 8 MiB mailbox budget one batch is up to ~1 GiB.

## Expected

Snapshot copying runs on the actor executor (bounded work per timer task) and the batch is capped by a byte budget as well as a frame count.

## Actual

Copies happen on the replication thread, and the only backpressure is `outboundQueueDepth()` (frames).

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1824` — batch calls `sendSync(cell, true)` inline.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1838` — deferred batches run on `replicationTimer`.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:836` — `sendSync` copies state and mailbox on the caller.

## Acceptance Criteria

- [x] Repair copies run off the replication timer.
- [x] A repair batch is bounded by a retained-byte budget, not only 128 frames.
- [x] `ReplicaRepairTest` still converges and the suite passes.

## Fix

## Fix

`pumpReplicaRepairs` only dequeues and dispatches: each snapshot is copied on the actor executor, so the single replication timer never blocks on a full mailbox. A batch now also stops at an estimated-byte budget (`REPAIR_BATCH_BYTES`, 16 MiB) using `ActorCell.estimatedSnapshotBytes()` (state capacity plus mailbox bytes) in addition to the 128-frame cap and the outbound-queue pressure check.

Verification: `.\mvnw.cmd test`; `ReplicaRepairTest` and `FastRestartTest` stay green.
