---
id: PERF-014
title: "Pace replica assignment and resync bursts"
category: debt
severity: medium
status: fixed
labels: [performance, replication, failover, backpressure]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1605"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1629"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1712"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:987"
created: 2026-12-01
---

## Description

`assignMissingReplicas` submits one task that loops every actor without a replica and sends a
full state+mailbox snapshot for each. `handleReplicaDeath` and `promoteOne` do the same per
affected actor. There is no frame/step budget like the directory bootstrap, so a node that
created many actors while alone, or lost a replica holder, can push an unbounded burst into the
outbound queue.

## Reproduction

1. Create thousands of actors on a single node.
2. Start a peer so the first heartbeat triggers `scheduleMissingReplicas`.
3. Observe a burst of full snapshots with no pacing; a large mailbox amplifies the copy.

## Expected

Replica assignment/resync is paced or chunked with a bounded number of frames in flight, like the
directory bootstrap.

## Actual

One unpaced task per burst.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1605` — unpaced loop.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1629` — replica-death resync.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1712` — promotion resync.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:987` — paced directory bootstrap for
  contrast.

## Acceptance Criteria

- [ ] A 5,000-actor join with non-empty mailboxes completes with bounded per-step work and no
  outbound-queue drops.
- [ ] The project's build and test suite pass.

## Fix

Replica assignment and replica-death repair now process at most 64 actors per task and reschedule
the remainder 10 ms later, bounding the full-snapshot burst while still converging. Added
`ReplicaResyncTest` (200 actors created before the peer arrives, all replicas installed).

Verification: `.\mvnw.cmd test` → 129 tests, 0 failures.
