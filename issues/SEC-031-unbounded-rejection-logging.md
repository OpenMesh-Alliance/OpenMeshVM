---
id: SEC-031
title: "Rejection and accept-failure logging is unbounded and attacker-paced"
loop: production-readiness
category: bug
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/transport/TcpTransport.java:219", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:211"]
owner_action: false
created: 2026-12-01
---

## Description

Every over-limit connection emits one `WARNING`, and every accept failure emits one per backoff tick
(10/s/acceptor by default). The same file already rate-limits the outbound equivalent with
`lastDropWarnNanos`/`droppedFrames`.

## Why It Matters

An unauthenticated peer dictates log volume: disk fill, log-pipeline saturation, and loss of the
audit trail that would show the attack. The rejection event also drops the `remote` and
`waitedMillis` it carries, so the lines cannot even be correlated.

## Detection / Reproduction

`TcpTransport.java:211-223`; loop connect/close against a saturated listener.

## Expected

At most one line per interval with a suppressed-count summary, plus the remote address.

## Actual

One line per event, no dedup, no attribution.

## Acceptance Criteria

- [x] Rejection and accept-failure logs are rate-limited like the outbound path.
- [x] The line includes the remote address and the suppressed count.
- [x] Test: N rejections produce at most one log record.
- [x] Full suite green.

## Fix

`TcpTransport`'s event bridge throttles `rejectedOverLimit` and `acceptFailed` to one WARNING per
5 s window and folds the rest into a `(N similar suppressed)` suffix; the rejection line carries the
remote address and waited time.

Test: `RejectionLogThrottleTest.aRejectionFloodProducesAtMostOneLine`.

Verification: `.\mvnw.cmd -B test` -> 366 tests, 0 failures.