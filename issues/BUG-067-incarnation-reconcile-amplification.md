---
id: BUG-067
title: "Rate-limit restart reconciliation triggered by heartbeat incarnation"
category: bug
severity: medium
status: fixed
labels: [security, resource-exhaustion, replication]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1300"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2050"
created: 2026-12-01
---

## Description

Any higher heartbeat incarnation was treated as a restart and ran the full promotion/scan/resnapshot sequence. A member could bump the incarnation on every heartbeat and force full state copies of every replicated actor indefinitely.

## Fix

`claimRestartReconcile` allows one reconciliation per peer per second; further bumps are ignored. Genuine restarts are a single bump and still reconcile immediately.

Test: `IncarnationRateTest.repeatedIncarnationBumpsDoNotResnapshotEveryHeartbeat` (five bumps, at most two syncs including the normal retry); `FastRestartTest` stays green.

Verification: `.\mvnw.cmd test`.
