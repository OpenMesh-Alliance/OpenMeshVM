---
id: FEAT-001
title: "No health counters for inbound admission rejections or accept failures"
loop: production-readiness
category: feature
severity: medium
status: fixed
tier: 2
labels: [openmeshvm, transport]
files: ["src/main/java/org/openmesh/vm/runtime/NodeHealth.java:12", "src/main/java/org/openmesh/vm/transport/TcpTransport.java:211"]
owner_action: false
created: 2026-12-01
---

## Description

`NodeHealth` carries no inbound-connection, admission-rejection, or accept-failure field. The only
signal is a repeating `WARNING` per event.

## Why It Matters

You cannot alert on "40 % of inbound connects are being rejected" or on "this node stopped accepting
three minutes ago", and the WARN flood itself becomes the outage. `STATUS` cannot distinguish a node
that is accepting from one that is not.

## Detection / Reproduction

`NodeHealth.java:12-22` lists frames and replication counters only; `TcpTransport.java:211-223` logs
instead of counting.

## Expected

Monotonic counters exposed through `NodeHealth`/`STATUS`, with a rate-limited log on top.

## Actual

Per-event log lines, no aggregate.

## Acceptance Criteria

- [x] Counters for admission rejections and accept failures appear in `NodeHealth` and `STATUS`.
- [x] Test: N over-limit connects leave `N` counted and at most one log line.
- [x] Full suite green.

## Fix

`TcpTransport` counts `inboundRejections` and `acceptFailures` (monotonic, incremented in the event
bridge before the rate-limited log). `NodeHealth` carries both and `STATUS` prints
`inboundRejected=`/`acceptFailures=`.

Test: `InboundCountersTest.rejectionsAreCountedAndLoggedAtMostOnce` (10 over-limit connects -> 10
counted, at most one log line).

Verification: `.\mvnw.cmd -B clean test` -> 387 tests, 0 failures.