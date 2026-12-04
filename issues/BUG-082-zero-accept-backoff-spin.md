---
id: BUG-082
title: "Zero accept backoff turns persistent accept errors into a hot spin"
loop: production-readiness
category: bug
severity: low
status: fixed
tier: 2
labels: [openmeshvm, socket]
files: ["src/main/java/org/openmesh/vm/socket/Acceptor.java:48", "src/main/java/org/openmesh/vm/socket/SocketServerConfig.java:167"]
owner_action: false
created: 2026-12-01
---

## Description

`acceptBackoff(Duration.ZERO)` is explicitly allowed by validation, and `pause(0)` returns
immediately. A persistently failing `accept()` (EMFILE/ENFILE) then becomes
`accept -> throw -> acceptFailed -> accept` with no yield.

## Why It Matters

One fd-limit condition escalates into 100 % CPU plus one event per iteration — an unbounded log or
metric storm on top of the burn, instead of backing off.

## Detection / Reproduction

`Acceptor.java:48`; configure `acceptBackoff(ZERO)`, lower the fd limit below the connection count.

## Expected

Accept failures always apply a nonzero floor.

## Actual

The loop spins with no delay.

## Acceptance Criteria

- [x] `accept()` failures always sleep at least a small floor (or back off exponentially).
- [x] Test: persistent failure with backoff 0 does not spin.
- [x] Full suite green.

## Fix

`Acceptor.pause` always sleeps at least 10 ms, so a persistently failing `accept()` (EMFILE/ENFILE)
cannot spin even when `acceptBackoff(ZERO)` is configured; larger configured backoffs are unchanged.

Test: `AcceptBackoffTest.aZeroBackoffStillYieldsOnPersistentFailure` (781,904 accept calls in 300 ms
before, about 30 after).

Verification: `.\mvnw.cmd -B test` -> 368 tests, 0 failures.