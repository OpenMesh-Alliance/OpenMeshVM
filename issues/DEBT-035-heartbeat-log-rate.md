---
id: DEBT-035
title: "Rate-limit heartbeat debug logging"
category: debt
severity: low
status: fixed
labels: [observability, logging, heartbeat]
files:
  - "src/main/java/org/openmesh/vm/runtime/OpenMeshNode.java:964"
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:750"
created: 2026-12-01
---

## Description

`--log-level DEBUG` logged every heartbeat sent and received (10-20 records/s) plus every failed heartbeat send to an unreachable peer, roughly 1.8 million records/day for one dead peer. Debugging an outage could fill the log volume and drown the WARN/ERROR records.

## Acceptance Criteria

- [x] Heartbeat sent/received/send-failure debug records are emitted at most once per second.
- [x] A bounded-window test with a dead peer stays under a documented rate.
- [x] The project's build and test suite pass.

## Fix

`OpenMeshNode` uses `debugDue` (one record per second for sent and received heartbeats); `TcpTransport` rate-limits the heartbeat send-failure debug record the same way. The `droppedFrames` counter keeps the true volume visible.

Test: `HeartbeatLogRateTest.heartbeatDebugLoggingIsRateLimited` (2 s against an unreachable peer, under 20 records). Verification: `.\mvnw.cmd test`.
