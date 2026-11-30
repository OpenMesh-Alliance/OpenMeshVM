---
id: BUG-031
title: "Honour caller deadlines for local queries and flushes"
category: bug
severity: high
status: fixed
labels: [api, liveness, timeouts]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:253"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:547"
created: 2026-11-30
---

## Description

Local `queryState`/`flush` waited on the actor's `stateLock` on the caller thread before their timed future, so a busy actor blocked them indefinitely despite the supplied timeout.

## Reproduction

Blocking actor; `queryState(actor,100ms)` and `flush(actor,100ms)` still hung for the handler duration.

## Expected

The caller deadline bounds local reads/flushes; on expiry they throw `IllegalStateException`.

## Actual

Unbounded lock wait.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:253` — local query branch.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:547` — flush calls `sendSync` before waiting.

## Acceptance Criteria

- [ ] Local query/flush fail within a small tolerance of their timeout while an actor is busy.
- [ ] A regression test covers both.
- [ ] Full suite passes.

## Fix

Local queries submit `stateView` to the actor executor and time out on the future; `flush` submits `sendSync` off-thread and the caller waits only on the flush future.

Test: `LocalTimeoutTest.localQueryAndFlushHonourTheirDeadline`. Verification: `.\mvnw.cmd test` (84 tests, 0 failures).
