---
id: DEBT-028
title: "Replace fixed sleeps in the named tests with deadline polling"
category: debt
severity: low
status: fixed
labels: [tests, flakiness]
files:
  - "src/test/java/org/openmesh/vm/runtime/ReplicationTickTest.java:53"
  - "src/test/java/org/openmesh/vm/runtime/ResourceLimitTest.java:49"
  - "src/test/java/org/openmesh/vm/runtime/EpochBoundTest.java:32"
created: 2026-12-01
---

## Description

SPEC §8 asks for explicit polling with a deadline instead of wall-clock sleeps. Several tests still sleep and then assert: `ReplicationTickTest` sleeps 500 ms plus 600 ms before comparing dispatch counts, `ResourceLimitTest` sleeps 500 ms before asserting a queue bound, and `EpochBoundTest` sleeps after hostile frames. These can pass without exercising the behaviour and fail on slow CI.

## Evidence

- `src/test/java/org/openmesh/vm/runtime/ReplicationTickTest.java:53` — two fixed sleeps.
- `src/test/java/org/openmesh/vm/runtime/ResourceLimitTest.java:49` — fixed sleep before a bound assertion.
- `src/test/java/org/openmesh/vm/runtime/EpochBoundTest.java:32` — fixed sleep after a forged frame.

## Acceptance Criteria

- [x] The named tests wait on an observable condition with a deadline (or a latch), except where a fixed observation window is the behaviour under test.
- [x] Three consecutive full-suite runs are green.

## Fix

## Fix

`ResourceLimitTest.transferRespectsTheDirectoryLimit` and the three `EpochBoundTest` cases replace their fixed sleeps with a FIFO marker tell from the same peer: once the tell is processed, every frame sent before it on that connection has been handled. `ReplicationTickTest` keeps a deliberate observation window because counting dispatches over a window is the behaviour under test.

Verification: `.\mvnw.cmd test` (156 tests, 0 failures, three consecutive runs at the end of the round).
