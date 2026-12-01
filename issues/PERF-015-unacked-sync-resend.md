---
id: PERF-015
title: "Back off and reuse snapshots while a STATE_SYNC is unacknowledged"
category: debt
severity: high
status: open
labels: [performance, replication, backpressure]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:841"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:862"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:191"
created: 2026-12-01
---

## Description

`replicatorTick` re-snapshots and re-encodes a dirty actor every 50 ms until a `STATE_ACK`
arrives. `markSyncSent` records the version sent, but no caller reads it; `beginSync` only
prevents overlapping tasks and is released when the frame is enqueued, not when the ack arrives.
A silently slow or non-acking replica therefore receives ~20 full copies per second with no
backoff.

## Reproduction

One actor, a peer that handshakes and heartbeats but never sends `STATE_ACK`:
`STATESYNC_FRAMES_IN_1S=26`, distinct versions `[0, 1]` — the same version encoded ~25 times.

## Expected

One snapshot per version is in flight; a resend waits for a retry deadline/backoff, and no state
is re-copied while its snapshot is unacknowledged.

## Actual

Every tick copies and queues the full state again.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:841` — tick sends while dirty.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:862` — fresh snapshot id per send.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:191` — `beginSync` released on enqueue.
- `markSyncSent` fields have no readers.

## Acceptance Criteria

- [ ] A non-acking peer receives a bounded number of frames per second (backoff), not one per tick.
- [ ] A version already in flight is not re-snapshotted until the retry deadline.
- [ ] The project's build and test suite pass.

## Fix

<!-- Filled in the same commit as the fix. -->
