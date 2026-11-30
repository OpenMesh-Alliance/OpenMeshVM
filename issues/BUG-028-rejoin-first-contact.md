---
id: BUG-028
title: "Re-admit a dead peer on first contact and on resuming incarnation"
category: bug
severity: critical
status: fixed
labels: [membership, recovery, liveness]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:816"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:158"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1528"
created: 2026-11-30
---

## Description

`lastIncarnation` was only written on the first heartbeat, but a peer that was down when the node started is marked dead without any recorded incarnation. Its later heartbeat had `previous == null` and was ignored forever; broadcasts skip dead peers, so the partition became permanent. Equal-incarnation resumes after a GC pause had the same fate.

## Reproduction

Start A with B down, wait past the failure timeout, start B: both stay `isAlive=false`, B never learns placements. A suspended node resumes with the same incarnation and is also ignored.

## Expected

First contact (no previous incarnation) and a resuming live node (equal incarnation) are re-admitted; a restart (higher incarnation) is re-admitted; a peer that explicitly sent `LEAVE` needs a strictly newer incarnation.

## Actual

Permanent partition.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:816` — `previous != null && >` guard.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:158` — start seeds liveness only.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1528` — broadcasts skip dead.

## Acceptance Criteria

- [ ] First contact after a local timeout is admitted and triggers directory bootstrap.
- [ ] Equal incarnation resumes; `LEAVE` requires a strictly newer incarnation.
- [ ] Regression tests cover never-contacted rejoin and delayed heartbeats after LEAVE.
- [ ] Full suite passes.

## Fix

Dead peers are re-admitted when no incarnation was recorded or when the heartbeat incarnation is >= the last one; an explicit `LEAVE` records a tombstone that only a strictly newer incarnation clears. `RejoinNeverContactedTest` covers the first-contact case; `GracefulLeaveTest` guards against resurrection by delayed heartbeats.

Verification: `.\mvnw.cmd test` (78 tests, 0 failures).
