---
id: DEBT-044
title: "Design acceptance matrix is not covered by tests"
loop: production-readiness
category: debt
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/test/java/org/openmesh/vm/socket/SocketServerAcceptTest.java:14", "docs/superpowers/specs/2026-12-01-socket-library-design.md:392"]
owner_action: false
created: 2026-12-01
---

## Description

Design S1 names `ConcurrentAcceptanceTest` (100 concurrent clients, each accounted once). It does not
exist; the nearest test opens its two clients sequentially in a loop. No test uses `acceptors > 1` or
`ThreadMode.VIRTUAL`, and `draining`/`drained`/`suspended`/`resumed`/`listenerBound` have no test.

## Why It Matters

Concurrent accept and accounting, the multi-acceptor path, and the virtual-thread branch can regress
without a failing test. The design's own proof table overstates what the suite does.

## Detection / Reproduction

`SocketServerAcceptTest.java:14-34` (sequential loop); no `ConcurrentAcceptanceTest` in
`src/test/java/org/openmesh/vm/socket/`.

## Expected

Every S-row in the design has a test that proves it.

## Actual

S1, the acceptors>1 path, the VIRTUAL branch, and the lifecycle events have none.

## Acceptance Criteria

- [x] `ConcurrentAcceptanceTest`: 100 clients, each counted once, count returns to 0.
- [x] An accept test parameterized over `acceptors={1,2}` and `ThreadMode={PLATFORM,VIRTUAL}`.
- [x] Lifecycle events asserted at least once.
- [x] Full suite green.

## Fix

Added `ConcurrentAcceptanceTest`: 100 concurrent clients are each accepted and closed exactly once and
the accounting returns to zero; a matrix test runs `acceptors={1,2}` with both thread modes; and
`listenerBound`/`suspended`/`resumed`/`draining`/`drained` are asserted once per transition.

Verification: `.\mvnw.cmd -B test` -> 386 tests, 0 failures.