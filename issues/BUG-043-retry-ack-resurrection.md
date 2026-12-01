---
id: BUG-043
title: "Make pending-tell and pending-push retries conditional on still being current"
category: bug
severity: medium
status: fixed
labels: [delivery, race, retry, resource-limit]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:624"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:656"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1014"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1313"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:682"
created: 2026-12-01
---

## Description

`retryTells` reads an entry and later unconditionally re-inserts an updated copy. A concurrent ack may remove the same key and decrement `pendingTellBytes`; the retry then resurrects the entry without incrementing the counter, and expiry can decrement again. The pending-push loop has the same read/reinsert pattern and can resend after a completed move.

## Expected

Retries compare-and-replace only if the entry is still the same instance, and byte accounting moves exactly once with ownership of the entry.

## Actual

An ack/retry race can resurrect an acknowledged tell, make the byte budget negative, or resend a completed push.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:624` — retry loop reads entries.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:656` — unconditional re-insert.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1014` — ack removes and decrements.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:1313` — push ack removes.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:682` — push retry re-inserts.

## Acceptance Criteria

- [x] A retry cannot re-insert an entry removed by a concurrent ack.
- [x] The byte counter never goes negative and matches retained bytes.
- [x] A regression test races acks with retries and verifies one delivery.

## Fix

Retry expiry, delivery, and rescheduling now use `remove(key, expected)` / `replace(key, expected, next)` on the pending tables. An ack that removes the entry makes the racing retry fail its conditional update, so it cannot resurrect the entry, decrement the byte budget twice, or resend a completed push.

Test: `RetryAckRaceTest.ackedTellsDoNotResurrectUnderRetryPressure`. Verification: `.\mvnw.cmd test` (104 tests, 0 failures).
