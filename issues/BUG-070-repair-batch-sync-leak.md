---
id: BUG-070
title: "Release the initial-sync guard when a repair batch ends"
category: bug
severity: high
status: fixed
labels: [replication, availability, regression]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:2124"
created: 2026-12-01
---

## Description

The in-flight guard added to the paced replica-repair pump was taken before the batch byte check. When the check failed, the actor was re-queued and the pump broke out of the loop without releasing the guard, leaving `syncScheduled` set forever. Every later retry was skipped and a whole batch boundary of actors (observed: 20 of 100 one-MiB replicas) never converged; `STATUS` showed `lag=20`, `repairs=0`.

## Fix

The byte check now runs before `beginSync`; the guard is only taken for a copy that is actually dispatched and is released by the dispatch's `finally`.

Test: `ReplicaRepairTest.aBulkRepairWithRealStateRespectsTheOutboundByteBudget` (100 x 1 MiB, converges).

Verification: `.\mvnw.cmd test`.
