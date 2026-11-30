---
id: SEC-002
title: "Bound retained replica snapshots and directory entries"
category: bug
severity: medium
status: fixed
labels: [security, memory, resource-exhaustion]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:530"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:532"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:518"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:24"
  - "src/main/java/org/openmesh/vm/transport/Codec.java:23"
created: 2026-11-30
---

## Description

Every accepted `STATE_SYNC` is retained as a `ReplicaData` under an arbitrary actor id, with a single-frame limit of 16 MiB but no aggregate bound. Every announced `PLACEMENT` is retained too, and no eviction path exists for a live foreign owner. A peer can add snapshots and placements under fresh ids until the heap is exhausted.

## Reproduction

1. Connect a raw client with `HELLO`.
2. Send eight `StateSync` frames with distinct actor ids and 1,000,000-byte states.
3. Inspect retained replica and directory counts.

Harness: `C:\Users\maxbo\AppData\Local\Temp\opencode\omvm-sec\SyncRepro.java` (run against `target/classes`).

## Expected

Retained replica bytes and/or replica+directory entry counts are bounded by a configured limit; frames beyond the limit are dropped with a logged reason.

## Actual

Observed:

```
replica entries=8 retainedStateBytes=8000000
directory entries=8
```

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:532` — stores every sync as replica data.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:518` — no capacity/count check on receipt.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:24` — retains every placement.
- `src/main/java/org/openmesh/vm/transport/Codec.java:23` — 16 MiB per-frame limit only, no aggregate cap.

## Acceptance Criteria

- [ ] Retained replica bytes and entry counts are bounded by configuration.
- [ ] Frames beyond the limit are dropped with a logged reason and do not allocate the full state.
- [ ] A test proves the bound under repeated distinct-id syncs.
- [ ] Full suite passes.

## Fix

Replica count and directory size are now bounded (`Builder.maxReplicas`, default 10,000; `Builder.maxDirectoryEntries`, default 100,000). `STATE_SYNC` for an unknown actor is rejected before storing or acknowledging when either limit is reached; `PLACEMENT` for an unknown actor is dropped. Because per-state size is already capped at the node's block size, the aggregate retained state is bounded by `maxReplicas * stateCapacity`.

Test: `RetainedStateBoundTest.peerSnapshotsAndPlacementsRespectTheirLimits`. Verification: `.\mvnw.cmd test` (43 tests, 0 failures).
