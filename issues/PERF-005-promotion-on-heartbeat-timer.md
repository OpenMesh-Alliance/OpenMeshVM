---
id: PERF-005
title: "Run promotion and dead-peer cleanup off the heartbeat timer"
category: debt
severity: high
status: fixed
labels: [performance, failure-detection, split-brain]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1255"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1318"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1390"
created: 2026-11-30
---

## Description

`markDead` promoted every replica and scanned the whole directory on the single heartbeat timer thread; only `handleReplicaDeath` had been moved off. With 20k replicas this blocked the timer for ~262 ms (up to ~1.3 s at the directory default), delaying heartbeats and other failure detection and cascading into false deaths.

## Reproduction

`ProbeB`: 20,000 replicas, 4 KiB state, replacement available; `markDead("b")` blocked the timer 262 ms and dropped ~82k outbound frames.

## Expected

Promotion, placement cleanup, and replica repair run off the failure-detection thread.

## Actual

All three ran inline in `markDead` on the heartbeat thread.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1255` — `markDead` on the heartbeat path.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1318` — promotion loop.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1390` — directory cleanup.

## Acceptance Criteria

- [ ] `markDead` performs no promotion/cleanup on the timer thread.
- [ ] Heartbeats continue during a bulk promotion.
- [ ] Full suite passes.

## Fix

`markDead` now submits promotion, placement cleanup, and replica repair as one task on the actor executor; the heartbeat timer only records death and schedules the repair.

Verification: `.\mvnw.cmd test` (76 tests, 0 failures).
