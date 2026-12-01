---
id: DEBT-021
title: "Share blocking-actor and log-capture test helpers"
category: debt
severity: low
status: fixed
labels: [tests, duplication, maintainability]
files:
  - "src/test/java/org/openmesh/vm/runtime/MailboxBoundTest.java:22"
  - "src/test/java/org/openmesh/vm/runtime/ConcurrentMoveTest.java:24"
  - "src/test/java/org/openmesh/vm/runtime/TimerIsolationTest.java:16"
  - "src/test/java/org/openmesh/vm/runtime/FailureTelemetryTest.java:19"
  - "src/test/java/org/openmesh/vm/runtime/TransportFailureLogTest.java:17"
created: 2026-12-01
---

## Description

A blocking/latch actor is redefined in at least eleven tests, and `CapturingHandler` is duplicated in three. Changes to latch or log-capture semantics must be repeated across all copies.

## Expected

One blocking actor and one log-capture helper live in a shared test utility.

## Actual

The same test scaffolding is copied, so tests drift.

## Evidence

- `src/test/java/org/openmesh/vm/runtime/MailboxBoundTest.java:22` — local blocking actor.
- `src/test/java/org/openmesh/vm/runtime/ConcurrentMoveTest.java:24` — another copy.
- `src/test/java/org/openmesh/vm/runtime/TimerIsolationTest.java:16` — another copy.
- `src/test/java/org/openmesh/vm/runtime/FailureTelemetryTest.java:19` — local capturing handler.
- `src/test/java/org/openmesh/vm/runtime/TransportFailureLogTest.java:17` — another capturing handler.

## Fix

`TestActors` (`Gate`, `Blocking`, `Slow`) and `TestLogs.CapturingHandler` are shared test helpers. The gate/slow actors in `MailboxBoundTest`, `ConcurrentMoveTest`, `TimerIsolationTest`, `ControlQueueIsolationTest`, `StateAckQueueTest`, `HealthNonBlockingTest`, and `FlushWaiterCapTest` now use them with instance latches instead of static copies, and `FailureTelemetryTest`, `NodeLogAttributionTest`, `UnreplicatedDurableTest`, and `TransportFailureLogTest` use the shared handler (removing four identical copies).

Verification: `.\mvnw.cmd test` (135 tests, 0 failures).


- [x] Shared helpers exist in `TestSupport` or a dedicated test utility.
- [x] The affected tests use them and the suite stays green.
