---
id: PERF-022
title: "Serve a data frame after a bounded control burst"
category: performance
severity: medium
status: fixed
labels: [qos, fairness, transport]
files:
  - "src/main/java/org/openmesh/vm/transport/TcpTransport.java:707"
created: 2026-12-01
---

## Description

Control frames were always preferred, so a peer sustaining small control requests could keep the control queue non-empty and starve state syncs, transfers, and flush barriers indefinitely; flushes and moves would time out rather than progress.

## Fix

After 32 consecutive control frames the writer serves one queued data frame (liveness stays first and does not count toward the burst).

Test: `ControlQosTest.aSustainedControlStreamDoesNotStarveData`.

Verification: `.\mvnw.cmd test`.
