---
id: PERF-015
title: "Pace replica-repair snapshots and retry dropped initial syncs"
category: debt
severity: medium
status: fixed
labels: [replication, burst, pacing, reconnect]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1554"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1578"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:440"
created: 2026-12-01
---

## Description

`assignMissingReplicas`/`handleReplicaDeath` send one full snapshot per actor in an unpaced loop. A 5,000-actor rejoin dropped 907 outbound frames; snapshots are copied before enqueue, so memory is O(full directory) regardless of the 4,096-frame bound. A dropped sync is not retried and the actor still advertises a replica.

## Expected

Repair snapshots are paced like directory bootstrap, and a dropped/unacked initial sync is retried until the version is acknowledged.

## Actual

Bursty copies and silent loss.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1554` — missing-replica loop.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1578` — replica-death loop.
- `src/main/java/org/openmesh/vm/transport/TcpTransport.java:440` — queue bound/drop.

## Fix

Replica repair now goes through a paced pump: `assignMissingReplicas`, `handleReplicaDeath`, and the restart path only assign the replica and enqueue the actor; `pumpReplicaRepairs` copies at most 128 snapshots per batch and defers 25 ms whenever the outbound queue exceeds 2,048 frames, so a large rejoin cannot burst-copy the directory or overflow the queue. The replication tick also retries an unacknowledged *initial* snapshot (no `STATE_ACK` yet) every retry interval, even when the actor is not dirty, so one dropped frame no longer leaves a permanently unbacked actor.

Tests: `ReplicaRepairTest.aDroppedInitialSyncIsRetriedUntilAcknowledged` (the fake replica ignores the first snapshot; the owner resends until acked) and `ReplicaRepairTest.aBulkReplicaRepairConvergesWithoutActorTraffic` (300 durable actors created with no peer, then a peer joins and all replicas converge). Verification: `.\mvnw.cmd test` (133 tests, 0 failures).


- [x] Repair is paced/bounded and `rejoin 5000` drops zero frames.
- [x] A dropped initial sync is retried until acked.
- [x] Replica counts converge without further actor traffic.
