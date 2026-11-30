---
id: BUG-013
title: "Make health non-blocking and include unreplicated, pressure, and age data"
category: bug
severity: high
status: fixed
labels: [observability, health, blocking]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:362"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:376"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:110"
  - "src/main/java/org/openmesh/vm/runtime/ActorCell.java:234"
  - "src/main/java/org/openmesh/vm/runtime/NodeHealth.java:9"
created: 2026-11-30
---

## Description

`health()` calls `cell.replicaNode()`, `lastAckedVersion()`, and `version()`, all synchronized on the actor's `stateLock`, which behavior holds for the whole handler. A slow actor therefore blocks the health endpoint for the handler duration. The snapshot also omits durable-but-unreplicated actors, mailbox/outbound-queue/off-heap pressure, dead peer identities with last-seen age, and the oldest pending tell/flush age.

## Reproduction

A durable actor whose handler sleeps 2 s: `health()` returned after 2001 ms. A single-node durable actor: `flush` returned success, health reported no unreplicated count, and no WARN was logged. Harnesses: production-gaps re-scan probe and `InboundQueueRepro`/performance probes.

## Expected

`health()` completes in a small bound even while an actor is busy and reports at least: durable local actors without a replica, allocated blocks/slabs, total mailbox depth, outbound queue depth/drops, dead peer ids + last-seen age, and oldest pending tell/flush age.

## Actual

Health blocks on `stateLock` and exposes only counts, with no unreplicated or pressure/age information.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:362` — `health()` reads locked cell fields.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:376` — lag counts only cells that already have a replica.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:110` — accessors synchronize on `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/ActorCell.java:234` — behavior holds `stateLock`.
- `src/main/java/org/openmesh/vm/runtime/NodeHealth.java:9` — record has only counts.

## Acceptance Criteria

- [ ] `health()` completes in <100 ms while a durable actor runs a 2 s handler.
- [ ] Health/`STATUS` reports unreplicated durable actors, allocator blocks/slabs, mailbox depth, outbound queue depth/drops, dead peers with last-seen age, and oldest pending tell/flush age.
- [ ] Regression tests cover the slow-actor latency and the new fields.
- [ ] Full suite passes.

## Fix

Health reads now use volatile snapshots (`version`, `lastAckedVersion`, `replicaNode`, `dirty`, epoch, mailbox depth) instead of taking an actor's `stateLock`. `NodeHealth` additionally reports durable actors without a replica, allocator blocks/slabs, total mailbox depth, outbound queue depth/dropped frames, dead peer ids with oldest last-seen age, and oldest pending tell/flush age; `STATUS` prints them.

Test: `HealthNonBlockingTest.healthCompletesWhileAnActorIsBusy`. Verification: `.\mvnw.cmd test` (66 tests, 0 failures).
