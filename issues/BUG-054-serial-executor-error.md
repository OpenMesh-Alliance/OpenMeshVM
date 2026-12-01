---
id: BUG-054
title: "Keep a per-peer inbound queue alive after a task throws an Error"
category: bug
severity: low
status: fixed
labels: [runtime, resilience, queues]
files:
  - "src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:54"
created: 2026-12-01
---

## Description

`SerialExecutor.drain` catches only `RuntimeException`. An `Error` from an inbound handler escapes with `running` still true, so later submissions are queued but never executed; the per-peer queue (tells, state syncs, acks, transfers) is silently dead until restart.

## Reproduction

Submit a task that throws `AssertionError`, then a counter task: the counter never runs (`submittedAfterError=3 ranAfterError=0`).

## Expected

The error is logged and the next queued task still runs.

## Actual

The drain loop stops permanently.

## Evidence

- `src/main/java/org/openmesh/vm/runtime/SerialExecutor.java:54` — catch narrowed to `RuntimeException`.

## Acceptance Criteria

- [x] A task that throws `Error` is logged and the next queued task still runs.
- [x] A regression submits an error-throwing task followed by a counter.
- [x] The project's build and test suite pass.

## Fix

## Fix

`drain` now catches `RuntimeException | Error` and logs it, so the queue keeps running. Test: `SerialExecutorErrorTest.anErrorDoesNotStopLaterTasks`.

Verification: `.\mvnw.cmd test`.
