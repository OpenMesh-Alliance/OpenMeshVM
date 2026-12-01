---
id: DEBT-027
title: "Finish migrating the remaining gate-actor test copies"
category: debt
severity: low
status: fixed
labels: [tests, duplication, maintainability]
files:
  - "src/test/java/org/openmesh/vm/runtime/ResourceLimitTest.java:22"
  - "src/test/java/org/openmesh/vm/runtime/MoveTimeoutTest.java:20"
  - "src/test/java/org/openmesh/vm/runtime/MoveTargetDeathTest.java:23"
  - "src/test/java/org/openmesh/vm/runtime/ReplicationIsolationTest.java:20"
  - "src/test/java/org/openmesh/vm/runtime/MigrationLossTest.java:22"
  - "src/test/java/org/openmesh/vm/runtime/MailboxByteFullTest.java:17"
  - "src/test/java/org/openmesh/vm/runtime/LocalTimeoutTest.java:18"
  - "src/test/java/org/openmesh/vm/runtime/MailboxPushBackoffTest.java:24"
  - "src/test/java/org/openmesh/vm/runtime/ReplicationTickTest.java:22"
created: 2026-12-01
---

## Description

DEBT-021 added `TestActors.Gate`/`Blocking`/`Slow` but nine tests still define their own latch-based actor with static latches, reintroducing cross-test coupling and the same 10 s release bound.

## Evidence

- `src/test/java/org/openmesh/vm/runtime/ResourceLimitTest.java:22` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/MoveTimeoutTest.java:20` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/MoveTargetDeathTest.java:23` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/ReplicationIsolationTest.java:20` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/MigrationLossTest.java:22` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/MailboxByteFullTest.java:17` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/LocalTimeoutTest.java:18` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/MailboxPushBackoffTest.java:24` — local latch actor.
- `src/test/java/org/openmesh/vm/runtime/ReplicationTickTest.java:22` — local slow actor.

## Acceptance Criteria

- [x] Every listed test uses `TestActors` with instance latches.
- [x] No local `implements Actor` latch class remains in those files.
- [x] The suite stays green.

## Fix

## Fix

All nine listed tests now use `TestActors.Gate`/`Blocking`/`Slow` with instance latches; `TestActors.Gate` gained an optional per-subsequent-message delay for the migration test. No local latch actor remains in those files.

Verification: `.\mvnw.cmd test` (156 tests, 0 failures).

## Fix (2026-12-01, final scan)

FailedMoveMailboxTest's Sum uses instance latches (no statics) and documents why it stays local: it must accumulate deltas rather than the shared gate's counter.

