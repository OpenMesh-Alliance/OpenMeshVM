---
id: DEBT-004
title: "Add regression tests for failure paths and convergence"
category: debt
severity: medium
status: fixed
labels: [testing, coverage, failure-paths]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:794"
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:341"
  - "src/main/java/org/openmesh/vm/runtime/Directory.java:18"
  - "src/main/java/org/openmesh/vm/api/ActorId.java:8"
created: 2026-11-30
---

## Description

Several core failure paths and invariants have no direct test: flush timeout/replication failure, a move that fails after freezing, directory convergence/tie-break, and `ActorId` validation. The current suite covers only happy paths for these, so regressions in recovery or placement convergence go unnoticed.

## Reproduction

Search the tests for the relevant assertions:

- `flush timed out` / `replication timed out` — no test references.
- `failMove` — only pre-freeze validation failures are tested.
- `Directory` — no `DirectoryTest` exists.
- `ActorId` — no validation test exists.

Run `.\mvnw.cmd test` (green) and inspect `src/test/java` for the gaps.

## Expected

Tests cover: a replica that never ACKs (flush throws within the timeout and the waiter map is empty); an unreachable target after freeze (move throws, actor stays, later tells process); directory higher-epoch/equal-epoch/no-change behavior; blank/too-long/invalid-character actor ids.

## Actual

No tests exercise these paths.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:794` — flush waiter timeout path.
- `src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:341` — `failMove` recovery path.
- `src/main/java/org/openmesh/vm/runtime/Directory.java:18` — convergence rule.
- `src/main/java/org/openmesh/vm/api/ActorId.java:8` — validation contract.
- `src/test/java/org/openmesh/vm/runtime/` — no `DirectoryTest`; `MigrationTest` only covers validation before freezing.

## Acceptance Criteria

- [ ] Tests cover flush timeout and cleanup, failed move recovery, directory convergence/tie-break, and actor-id validation.
- [ ] Each test fails when the corresponding behavior is broken.
- [ ] Full suite passes.

## Fix

Added direct coverage for the missing paths: `DirectoryTest` (higher epoch, equal-epoch node-id tie, lower/identical no-change), `ActorIdTest` (allowed classes, 255-byte boundary, blank/too-long/invalid rejection), and `FlushTimeoutTest` (a replica that never acks makes `flush` fail within the timeout and leaves no waiter behind). Failed-move recovery is already covered by `MigrationLossTest.failedMovePreservesTheDrainedMailbox`.

Verification: `.\mvnw.cmd test` (57 tests, 0 failures).
